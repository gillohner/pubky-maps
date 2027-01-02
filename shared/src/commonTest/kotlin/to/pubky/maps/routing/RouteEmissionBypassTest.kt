package to.pubky.maps.routing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.LocalDateTime
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.config.CritAirSticker
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.EmissionClass
import to.pubky.maps.config.GermanPlate
import to.pubky.maps.config.GermanSticker
import to.pubky.maps.config.SpanishDgtLabel
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.readBundledAssetText
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.visibleThroughPoints
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class RouteEmissionBypassTest {
    private lateinit var bundledZones: List<EmissionZone>

    private val weekdayMorning = LocalDateTime(2026, 12, 28, 10, 0)
    private val nightTime = LocalDateTime(2026, 12, 28, 22, 30)

    private val euro4Diesel =
        VehicleProfile(
            kind = VehicleKind.Car,
            fuelOrPlug = "fuel:diesel",
            emissionClass = EmissionClass.Euro4,
        )

    private val euro6Diesel =
        VehicleProfile(
            kind = VehicleKind.Car,
            fuelOrPlug = "fuel:diesel",
            emissionClass = EmissionClass.Euro6,
        )

    @BeforeTest
    fun setUp() {
        registerTestSearchAssets()
        val text = requireNotNull(readBundledAssetText("routing/lez.tsv.gz"))
        bundledZones = EmissionZoneStore.parse(text)
    }

    private fun readRoutingFixture(name: String): String =
        FileSystem.SYSTEM.read("src/commonTest/fixtures/routing/$name".toPath()) { readUtf8() }

    private fun parseDirectAndAlts(fileName: String): ValhallaRouteWithAlternatives =
        parseValhallaRouteWithAlternatives(readRoutingFixture(fileName), DistanceUnit.Kilometres)

    private fun parseSingleRoute(fileName: String): Route = parseValhallaRoute(readRoutingFixture(fileName), DistanceUnit.Kilometres)

    private fun boxZone(
        id: String,
        name: String,
        west: Double,
        south: Double,
        east: Double,
        north: Double,
        dieselMinEuro: Int? = 5,
        hours: String = "24/7",
        unknownRule: Boolean = false,
    ): EmissionZone {
        val flags = if (unknownRule) "unknown" else ""
        val minD = dieselMinEuro?.toString().orEmpty()
        val tsv =
            "Z\t$id\tDE\t$name\tlez\t$flags\t$minD\t\t\t\t\t\t$hours\t\t\tTest\t2026-12-30\thttps://example.org/$id\tTest rule\t\n" +
                "P\t$west,$south,$east,$north\t$west,$south;$east,$south;$east,$north;$west,$north;$west,$south\n"
        return EmissionZoneStore.parse(tsv).single()
    }

    @Test
    fun recordedLiveStuttgartRouteBypassesViaSouthThroughPointAndLetsUserSwitchToDirect() =
        runTest {
            val stuttgartDirect = parseDirectAndAlts("stuttgart-we-direct.route.json")
            val stuttgartBypass = parseSingleRoute("stuttgart-we-bypass.route.json")
            val stuttgartZone = bundledZones.first { it.id == "osm:r271888" }
            val askedWaypoints = mutableListOf<List<RouteWaypoint>>()
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(stuttgartDirect.route, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer =
                        RouteAnswer.Found(
                            stuttgartDirect.route,
                            "https://v.test",
                            alternatives = stuttgartDirect.alternatives,
                        )

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        askedWaypoints += waypoints
                        val through = waypoints.firstOrNull { it.through }?.point
                        // Live S point (lat < 48.72) yields the recorded south bypass; others still cross.
                        val route =
                            if (through != null && through.lat < 48.72) {
                                stuttgartBypass
                            } else {
                                stuttgartDirect.route
                            }
                        return RouteAnswer.Found(route, "https://v.test")
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(stuttgartZone) },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/1", GeoPoint(48.77, 9.33), GeoPoint(48.78, 9.00))
            advanceUntilIdle()

            assertTrue(askedWaypoints.size in 1..MAX_EMISSION_BYPASS_ATTEMPTS)
            val dir = requireNotNull(controller.directions.value)
            val found = dir.status as RouteStatus.Found
            assertEquals(stuttgartBypass, found.route)
            assertTrue(dir.emissionZones.none { it.severity == EmissionZoneSeverity.Blocked })
            val bypass = requireNotNull(dir.emissionBypass)
            assertTrue(bypass.taken)
            assertEquals("Avoids Stuttgart zone, +13 min", emissionBypassSummaryText(bypass))
            assertTrue(dir.bypassPoints.size == 1)
            assertTrue(visibleThroughPoints(dir, editingIndex = null).isEmpty())
            assertTrue(dir.stops.isEmpty())
            assertTrue(dir.canAddThroughPoint)
            val gpx = requireNotNull(routeGpxFile("Test", dir)).text
            assertFalse("<wpt" in gpx)

            // Switching back to the direct route keeps the detour offered and warns in red.
            controller.useDirectRoute()
            advanceUntilIdle()
            val directDir = requireNotNull(controller.directions.value)
            val directStatus = directDir.status as RouteStatus.Found
            assertEquals(0, directStatus.selectedIndex)
            assertEquals(stuttgartDirect.route, directStatus.route)
            assertTrue(directDir.emissionZones.any { it.severity == EmissionZoneSeverity.Blocked })
            assertEquals(false, directDir.emissionBypass?.taken)
            assertEquals("Avoid Stuttgart zone, +13 min", emissionBypassSummaryText(directDir.emissionBypass!!))
            assertTrue(directDir.bypassPoints.isEmpty())
            assertTrue(directDir.userChoseDirect)

            // Switching back to the detour re-enables the bypass.
            controller.useEmissionBypass()
            advanceUntilIdle()
            val backDir = requireNotNull(controller.directions.value)
            assertEquals(stuttgartBypass, (backDir.status as RouteStatus.Found).route)
            assertEquals(true, backDir.emissionBypass?.taken)
            assertTrue(backDir.bypassPoints.size == 1)
            assertFalse(backDir.userChoseDirect)
        }

    @Test
    fun berlinA100RouteWithBlockedCarHasNoWarningDetourOrExtraRequest() =
        runTest {
            val a100Route = parseDirectAndAlts("berlin-nw-se-direct.route.json")
            val blockedCar = VehicleProfile(kind = VehicleKind.Car, germanSticker = GermanSticker.None)
            var waypointCalls = 0
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(a100Route.route, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(a100Route.route, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        waypointCalls++
                        return RouteAnswer.Found(a100Route.route, "https://v.test")
                    }
                }
            val directWarnings = evaluateRouteEmissionZones(a100Route.route, blockedCar, bundledZones) { weekdayMorning }
            assertTrue(directWarnings.isEmpty(), "Expected no Berlin warning on A 100 route, got $directWarnings")

            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { blockedCar },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { bundledZones },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/a100", GeoPoint(52.42, 13.55), GeoPoint(52.60, 13.25))
            advanceUntilIdle()

            val dir = requireNotNull(controller.directions.value)
            assertTrue(dir.emissionZones.isEmpty(), "Expected no warning on A 100 route, got ${dir.emissionZones}")
            assertNull(dir.emissionBypass)
            assertTrue(dir.bypassPoints.isEmpty())
            assertEquals(0, waypointCalls)
        }

    @Test
    fun berlinRouteLeavingA100IntoRingIsStillBlocked() =
        runTest {
            val intoRingRoute = parseDirectAndAlts("berlin-a100-into-ring.route.json")
            val blockedCar = VehicleProfile(kind = VehicleKind.Car, germanSticker = GermanSticker.None)
            val warnings = evaluateRouteEmissionZones(intoRingRoute.route, blockedCar, bundledZones) { weekdayMorning }
            assertTrue(warnings.any { it.severity == EmissionZoneSeverity.Blocked && "Berlin" in it.line }, "got=$warnings")

            val fakeRouting =
                object : Routing, AlternativeRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(intoRingRoute.route, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(intoRingRoute.route, "https://v.test")
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { blockedCar },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { bundledZones },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/ring", GeoPoint(52.495, 13.34), GeoPoint(52.60, 13.25))
            advanceUntilIdle()

            val dir = requireNotNull(controller.directions.value)
            assertTrue(dir.emissionZones.any { it.severity == EmissionZoneSeverity.Blocked && "Berlin" in it.line })
            assertTrue(dir.hasBlockedDestinationZone())
            assertNull(dir.emissionBypass)
        }

    @Test
    fun berlinParallelStreetAndExitStreetNextToA100RemainBlocked() =
        runTest {
            val blockedCar = VehicleProfile(kind = VehicleKind.Car, germanSticker = GermanSticker.None)
            // Kalkhorster Straße (~16 m parallel to A 100 at Schmargendorf)
            val parallelStreetRoute =
                Route(
                    listOf(GeoPoint(52.4847, 13.3077), GeoPoint(52.4852, 13.3065)),
                    seconds = 30.0,
                    meters = 120.0,
                )
            val parallelWarnings = evaluateRouteEmissionZones(parallelStreetRoute, blockedCar, bundledZones) { weekdayMorning }
            assertTrue(
                parallelWarnings.any { it.severity == EmissionZoneSeverity.Blocked && "Berlin" in it.line },
                "Expected Kalkhorster Straße next to A 100 to remain Blocked, got $parallelWarnings",
            )

            // Wexstraße immediately beyond the Innsbrucker Platz A 100 exit
            val exitStreetRoute =
                Route(
                    listOf(GeoPoint(52.4783, 13.3450), GeoPoint(52.4795, 13.3380)),
                    seconds = 90.0,
                    meters = 550.0,
                )
            val exitWarnings = evaluateRouteEmissionZones(exitStreetRoute, blockedCar, bundledZones) { weekdayMorning }
            assertTrue(
                exitWarnings.any { it.severity == EmissionZoneSeverity.Blocked && "Berlin" in it.line },
                "Expected Wexstraße beyond A 100 exit to remain Blocked, got $exitWarnings",
            )
        }

    @Test
    fun recordedLiveBerlinDetourOverOneAndAHalfTimesIsOfferedNotTaken() =
        runTest {
            val berlinDirect = parseDirectAndAlts("berlin-ring-direct.route.json")
            val berlinSlowBypass = parseSingleRoute("berlin-ring-bypass.route.json")
            val berlinZone = bundledZones.first { it.id == "osm:r14980" }
            val blockedCar = VehicleProfile(kind = VehicleKind.Car, germanSticker = GermanSticker.None)
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(berlinDirect.route, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(berlinDirect.route, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        val through = waypoints.firstOrNull { it.through }?.point
                        val r =
                            if (through != null && through.lon > 13.48) {
                                berlinSlowBypass
                            } else {
                                berlinDirect.route
                            }
                        return RouteAnswer.Found(r, "https://v.test")
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { blockedCar },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(berlinZone) },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/2", GeoPoint(52.455, 13.445), GeoPoint(52.565, 13.435))
            advanceUntilIdle()

            val dir = requireNotNull(controller.directions.value)
            val found = dir.status as RouteStatus.Found
            // 67.4 min vs 33.3 min (> 1.5x): direct route stays selected, detour is offered.
            assertEquals(0, found.selectedIndex)
            assertEquals(berlinDirect.route, found.route)
            assertTrue(dir.emissionZones.any { it.severity == EmissionZoneSeverity.Blocked })
            val bypass = requireNotNull(dir.emissionBypass)
            assertFalse(bypass.taken)
            assertEquals("Avoid Berlin zone, +34 min", emissionBypassSummaryText(bypass))
            assertTrue(dir.bypassPoints.isEmpty())
            assertTrue(found.alternativeOptions.any { it.emissionNote == AlternativeEmissionNote.AvoidsBlockedZone })

            controller.useEmissionBypass()
            advanceUntilIdle()
            val afterAccept = requireNotNull(controller.directions.value)
            assertEquals(berlinSlowBypass, (afterAccept.status as RouteStatus.Found).route)
            assertEquals(true, afterAccept.emissionBypass?.taken)
            assertEquals("Avoids Berlin zone, +34 min", emissionBypassSummaryText(afterAccept.emissionBypass!!))
        }

    @Test
    fun guidanceDropsPassedBypassPointsAndKeepsZoneAvoidedAcrossReroutes() =
        runTest {
            val zone = boxZone("test:berlin-15", "Berlin", 13.30, 52.48, 13.45, 52.54)
            val start = GeoPoint(52.56, 13.41)
            val end = GeoPoint(52.46, 13.41)
            val direct = Route(listOf(start, GeoPoint(52.51, 13.37), end), seconds = 2_460.0, meters = 32_000.0)
            val bypassNorth =
                Route(
                    listOf(start, GeoPoint(52.56, 13.37), GeoPoint(52.56, 13.50), GeoPoint(52.46, 13.50), end),
                    seconds = 3_360.0,
                    meters = 41_000.0,
                )
            val rerouteWaypoints = mutableListOf<List<RouteWaypoint>>()
            var rerouteFromStartCount = 0
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        rerouteWaypoints += waypoints
                        val through = waypoints.firstOrNull { it.through }?.point
                        val avoidsBox = through != null && (through.lat >= 52.545 || through.lon >= 13.455)
                        return if (avoidsBox) {
                            val from = waypoints.first().point
                            val r =
                                if (from == start) {
                                    bypassNorth
                                } else {
                                    rerouteFromStartCount++
                                    val mid =
                                        when {
                                            through.lat >= 52.545 -> listOf(through, GeoPoint(52.56, 13.50), GeoPoint(52.46, 13.50))
                                            through.lon >= 13.455 -> listOf(through, GeoPoint(52.46, 13.50))
                                            else -> listOf(GeoPoint(52.46, 13.53), through)
                                        }
                                    Route(listOf(from) + mid + listOf(end), seconds = 2_900.0, meters = 35_000.0)
                                }
                            RouteAnswer.Found(r, "https://v.test")
                        } else {
                            RouteAnswer.Found(direct, "https://v.test")
                        }
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zone) },
                    nowAtPoint = { weekdayMorning },
                    timeSource = testScheduler.timeSource,
                )
            controller.start("osm:node/3", end, start)
            advanceUntilIdle()
            val planned = requireNotNull(controller.directions.value)
            assertEquals("Avoids Berlin zone, +15 min", emissionBypassSummaryText(planned.emissionBypass!!))
            val bypassPt = planned.bypassPoints.single().point

            controller.startGuidance(start, placeName = "SE Berlin")
            advanceUntilIdle()

            // Off-route BEFORE passing bypassPt -> reroute keeps the unpassed bypass point.
            val beforePassOff = GeoPoint(52.575, 13.41)
            controller.guide(beforePassOff)
            controller.guide(GeoPoint(52.577, 13.415))
            advanceUntilIdle()
            assertTrue(rerouteFromStartCount >= 1)
            assertTrue(rerouteWaypoints.last().any { it.through })
            assertTrue(
                controller.directions.value
                    ?.emissionZones
                    ?.none { it.severity == EmissionZoneSeverity.Blocked } == true,
            )

            // Passing the active bypass point increments passedBypass (dropped once passed).
            val activeBypassPt =
                requireNotNull(
                    controller.directions.value
                        ?.bypassPoints
                        ?.singleOrNull()
                        ?.point,
                )
            assertEquals(bypassPt, activeBypassPt)
            controller.guide(activeBypassPt)
            advanceUntilIdle()
            assertEquals(1, controller.directions.value?.passedBypass)

            // Going off-route AFTER passing bypassPt still checks for blocked zones on reroute and keeps the zone avoided.
            testScheduler.advanceTimeBy(60_000)
            val countBeforePostPass = rerouteWaypoints.size
            controller.guide(GeoPoint(52.52, 13.53))
            controller.guide(GeoPoint(52.519, 13.535))
            advanceUntilIdle()
            assertTrue(rerouteWaypoints.size > countBeforePostPass)
            assertTrue(
                controller.directions.value
                    ?.emissionZones
                    ?.none { it.severity == EmissionZoneSeverity.Blocked } == true,
            )
        }

    @Test
    fun nightHoursDestinationInsideBothEndsSeveralZonesUnknownRuleAndRequestCap() =
        runTest {
            val timedZone = boxZone("test:timed", "Timed", 10.0, 50.0, 10.2, 50.2, hours = "Mo-Fr 07:00-20:00")
            val unknownZone = boxZone("test:unk", "Unknown", 10.0, 50.0, 10.2, 50.2, dieselMinEuro = null, unknownRule = true)
            val zoneA = boxZone("test:a", "Alpha", 10.0, 50.0, 10.1, 50.1)
            val zoneB = boxZone("test:b", "Beta", 10.2, 50.0, 10.3, 50.1)

            // 1. Night hours: direct route gets Note (outside active hours), 0 bypass requests.
            var calls = 0
            val directInTimed = Route(listOf(GeoPoint(50.05, 9.9), GeoPoint(50.05, 10.1), GeoPoint(50.05, 10.3)), 1_000.0, 20_000.0)
            val simpleRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(directInTimed, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer = RouteAnswer.Found(directInTimed, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        calls++
                        return RouteAnswer.Found(directInTimed, "https://v.test")
                    }
                }
            val nightController =
                DirectionsController(
                    routing = simpleRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(timedZone) },
                    nowAtPoint = { nightTime },
                )
            nightController.start("osm:n1", directInTimed.points.last(), directInTimed.points.first())
            advanceUntilIdle()
            assertEquals(0, calls)
            assertNull(nightController.directions.value?.emissionBypass)

            // 2. Unknown rule only: Check warning, 0 bypass requests.
            calls = 0
            val unkController =
                DirectionsController(
                    routing = simpleRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(unknownZone) },
                    nowAtPoint = { weekdayMorning },
                )
            unkController.start("osm:n2", directInTimed.points.last(), directInTimed.points.first())
            advanceUntilIdle()
            assertEquals(0, calls)
            assertNull(unkController.directions.value?.emissionBypass)
            assertTrue(
                unkController.directions.value
                    ?.emissionZones
                    ?.any { it.severity == EmissionZoneSeverity.Check } == true,
            )

            // 3. Zone on both ends: 0 bypass requests, hasBlockedDestinationZone true, P+R search area outside.
            calls = 0
            val insideStart = GeoPoint(50.05, 10.05)
            val insideEnd = GeoPoint(50.08, 10.08)
            val bothEndsRoute = Route(listOf(insideStart, insideEnd), 300.0, 4_000.0)
            val bothEndsController =
                DirectionsController(
                    routing =
                        object : Routing, AlternativeRouting, WaypointRouting {
                            override suspend fun route(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                            ) = RouteAnswer.Found(bothEndsRoute, "https://v.test")

                            override suspend fun routeWithAlternatives(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                                vehicle: VehicleProfile,
                                maxAlternatives: Int,
                            ) = RouteAnswer.Found(bothEndsRoute, "https://v.test")

                            override suspend fun routeWaypoints(
                                waypoints: List<RouteWaypoint>,
                                mode: TravelMode,
                                vehicle: VehicleProfile,
                            ): RouteAnswer {
                                calls++
                                return RouteAnswer.Found(bothEndsRoute, "https://v.test")
                            }
                        },
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zoneA) },
                    nowAtPoint = { weekdayMorning },
                )
            bothEndsController.start("osm:n3", insideEnd, insideStart)
            advanceUntilIdle()
            assertEquals(0, calls)
            val bothDir = requireNotNull(bothEndsController.directions.value)
            assertTrue(bothDir.hasBlockedDestinationZone())
            val prArea = parkAndRideSearchArea(bothDir, bothEndsRoute, blockedDestinationZones(bothDir))
            assertFalse(isPointInsideZones(prArea.centre, listOf(zoneA)))

            // 4. Several zones (Alpha + Beta): reject candidate clearing only Alpha, accept candidate clearing both; cap <= 4.
            val directAB =
                Route(
                    listOf(GeoPoint(50.05, 9.9), GeoPoint(50.05, 10.05), GeoPoint(50.05, 10.25), GeoPoint(50.05, 10.4)),
                    1_200.0,
                    35_000.0,
                )
            val clearsAOnly =
                Route(
                    listOf(GeoPoint(50.05, 9.9), GeoPoint(50.15, 10.05), GeoPoint(50.05, 10.25), GeoPoint(50.05, 10.4)),
                    1_300.0,
                    38_000.0,
                )
            val clearsBoth = Route(listOf(GeoPoint(50.05, 9.9), GeoPoint(50.18, 10.15), GeoPoint(50.05, 10.4)), 1_500.0, 42_000.0)
            var multiCalls = 0
            val multiController =
                DirectionsController(
                    routing =
                        object : Routing, AlternativeRouting, WaypointRouting {
                            override suspend fun route(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                            ) = RouteAnswer.Found(directAB, "https://v.test")

                            override suspend fun routeWithAlternatives(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                                vehicle: VehicleProfile,
                                maxAlternatives: Int,
                            ) = RouteAnswer.Found(directAB, "https://v.test")

                            override suspend fun routeWaypoints(
                                waypoints: List<RouteWaypoint>,
                                mode: TravelMode,
                                vehicle: VehicleProfile,
                            ): RouteAnswer {
                                multiCalls++
                                return if (multiCalls == 1) {
                                    RouteAnswer.Found(clearsAOnly, "https://v.test")
                                } else {
                                    RouteAnswer.Found(clearsBoth, "https://v.test")
                                }
                            }
                        },
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zoneA, zoneB) },
                    nowAtPoint = { weekdayMorning },
                )
            multiController.start("osm:n4", directAB.points.last(), directAB.points.first())
            advanceUntilIdle()
            assertTrue(multiCalls in 1..MAX_EMISSION_BYPASS_ATTEMPTS)
            val multiDir = requireNotNull(multiController.directions.value)
            assertEquals(clearsBoth, (multiDir.status as RouteStatus.Found).route)
            assertEquals("Avoids Alpha and Beta zones, +5 min", emissionBypassSummaryText(multiDir.emissionBypass!!))

            // 5. All candidates remain blocked -> strictly capped at 4 requests, direct route stays selected.
            calls = 0
            val cappedController =
                DirectionsController(
                    routing = simpleRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(timedZone) },
                    nowAtPoint = { weekdayMorning },
                )
            cappedController.start("osm:n5", directInTimed.points.last(), directInTimed.points.first())
            advanceUntilIdle()
            assertEquals(MAX_EMISSION_BYPASS_ATTEMPTS, calls)
            assertNull(cappedController.directions.value?.emissionBypass)
        }

    @Test
    fun parkAndRideSearchExcludesBlockedZoneAndPrioritizesParkAndRideSites() =
        runTest {
            val zone = boxZone("test:pr", "Berlin", 13.30, 52.48, 13.45, 52.54)
            val area = SearchArea(centre = GeoPoint(52.475, 13.30), zoom = 13.0, halfDiagonalMeters = 5_000.0)
            val insideParking =
                PhotonPlace(
                    osm = OsmId(OsmType.Node, 1),
                    name = "City Parkhaus",
                    point = GeoPoint(52.50, 13.35),
                    osmKey = "amenity",
                    osmValue = "parking",
                    type = null,
                    street = null,
                    houseNumber = null,
                    postcode = null,
                    city = null,
                    state = null,
                    country = null,
                    rank = 0,
                )
            val outsidePlain =
                OfflinePlace(
                    name = "Aldi Parking",
                    osm = OsmId(OsmType.Node, 2),
                    key = "amenity",
                    value = "parking",
                    category = null,
                    point = GeoPoint(52.47, 13.28),
                )
            val outsidePr =
                OfflinePlace(
                    name = "P+R Wannsee",
                    osm = OsmId(OsmType.Node, 3),
                    key = "amenity",
                    value = "parking",
                    category = null,
                    point = GeoPoint(52.46, 13.26),
                    facts = mapOf("park_ride" to "yes"),
                )
            val services =
                object : PlaceSearch {
                    override suspend fun photon(
                        query: String,
                        area: SearchArea,
                        within: GeoBox?,
                    ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Answered(listOf(insideParking), "p")

                    override suspend fun pinakes(
                        query: String,
                        area: SearchArea,
                        viewer: String?,
                        within: GeoBox?,
                        filters: SearchFilters,
                    ): SourceAnswer<PinakesAnswer> = SourceAnswer.Answered(PinakesAnswer(), "k")

                    override suspend fun overpassCategory(
                        category: SearchCategory,
                        area: SearchArea,
                    ): SourceAnswer<List<OfflinePlace>> = SourceAnswer.Unreachable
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
                    ) = listOf(outsidePlain, outsidePr)
                }
            val searchController =
                SearchController(
                    search = services,
                    recents = InMemoryRecentSearchStore(),
                    scope = this,
                    debounce = kotlin.time.Duration.ZERO,
                    offline = offline,
                    io = UnconfinedTestDispatcher(testScheduler),
                )
            searchController.searchOutsideZones("Park and ride", area) { pt -> isPointInsideZones(pt, listOf(zone)) }
            advanceUntilIdle()
            val results = searchController.state.value.results
            assertTrue(results.none { it.place.title == "City Parkhaus" }, "Inside parking must be excluded: $results")
            assertEquals("P+R Wannsee", results.first().place.title)
        }

    @Test
    fun upgradingVehicleToCompliantReturnsToDirectRouteWithoutReaskingServer() =
        runTest {
            val stuttgartDirect = parseDirectAndAlts("stuttgart-we-direct.route.json")
            val stuttgartBypass = parseSingleRoute("stuttgart-we-bypass.route.json")
            val stuttgartZone = bundledZones.first { it.id == "osm:r271888" }
            var activeVehicle = euro4Diesel
            var routeCalls = 0
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ) = RouteAnswer.Found(stuttgartDirect.route, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer {
                        routeCalls++
                        return RouteAnswer.Found(stuttgartDirect.route, "https://v.test", stuttgartDirect.alternatives)
                    }

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        val through = waypoints.firstOrNull { it.through }?.point
                        val r = if (through != null && through.lat < 48.72) stuttgartBypass else stuttgartDirect.route
                        return RouteAnswer.Found(r, "https://v.test")
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { activeVehicle },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(stuttgartZone) },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/1", GeoPoint(48.77, 9.33), GeoPoint(48.78, 9.00))
            advanceUntilIdle()
            assertEquals(1, routeCalls)
            assertEquals(stuttgartBypass, (controller.directions.value?.status as RouteStatus.Found).route)

            // Upgrading to Euro 6 returns to the faster direct route with 0 extra server route calls.
            activeVehicle = euro6Diesel
            controller.onVehicleChanged(activeVehicle)
            advanceUntilIdle()
            assertEquals(1, routeCalls)
            val afterUpgrade = requireNotNull(controller.directions.value)
            assertEquals(stuttgartDirect.route, (afterUpgrade.status as RouteStatus.Found).route)
            assertNull(afterUpgrade.emissionBypass)
            assertTrue(afterUpgrade.bypassPoints.isEmpty())
            assertNotNull(afterUpgrade.emissionZones)
        }

    @Test
    fun draggingThroughPointOnBypassRouteKeepsBypassLineAndUseDirectRouteReasksDirect() =
        runTest {
            val zone = boxZone("test:berlin-drag", "Berlin", 13.30, 52.48, 13.45, 52.54)
            val start = GeoPoint(52.56, 13.41)
            val end = GeoPoint(52.46, 13.41)
            val direct = Route(listOf(start, GeoPoint(52.51, 13.37), end), seconds = 2_460.0, meters = 32_000.0)
            val bypassNorth =
                Route(
                    listOf(start, GeoPoint(52.56, 13.37), GeoPoint(52.56, 13.50), GeoPoint(52.46, 13.50), end),
                    seconds = 3_360.0,
                    meters = 41_000.0,
                )
            val draggedBypass =
                Route(
                    listOf(start, GeoPoint(52.56, 13.37), GeoPoint(52.57, 13.45), GeoPoint(52.56, 13.50), GeoPoint(52.46, 13.50), end),
                    seconds = 3_540.0,
                    meters = 43_000.0,
                )
            val draggedDirect =
                Route(listOf(start, GeoPoint(52.57, 13.45), GeoPoint(52.51, 13.37), end), seconds = 2_700.0, meters = 35_000.0)
            val askedWaypoints = mutableListOf<List<RouteWaypoint>>()
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        askedWaypoints += waypoints
                        val throughCount = waypoints.count { it.through }
                        val hasBypassPt =
                            waypoints.any {
                                it.through &&
                                    it.point.lat < 52.565 &&
                                    (it.point.lat >= 52.545 || it.point.lon >= 13.455 || it.point.lat <= 52.475 || it.point.lon <= 13.295)
                            }
                        val hasUserDrag = waypoints.any { it.through && it.point.lat >= 52.565 }
                        val r =
                            when {
                                throughCount >= 2 || (hasBypassPt && hasUserDrag) -> draggedBypass
                                hasUserDrag -> draggedDirect
                                hasBypassPt -> bypassNorth
                                else -> direct
                            }
                        return RouteAnswer.Found(r, "https://v.test")
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zone) },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/drag", end, start)
            advanceUntilIdle()
            val initial = requireNotNull(controller.directions.value)
            assertEquals(1, initial.bypassPoints.size)
            assertNotNull(initial.emissionBypass)

            controller.addThroughPoint(GeoPoint(52.56, 13.44), GeoPoint(52.57, 13.45))
            advanceUntilIdle()

            val afterDrag = requireNotNull(controller.directions.value)
            assertEquals(1, afterDrag.bypassPoints.size)
            assertEquals(1, afterDrag.throughPoints.size)
            val afterDragBypass = requireNotNull(afterDrag.emissionBypass)
            assertTrue(afterDragBypass.taken)
            assertEquals("Avoids Berlin zone", emissionBypassSummaryText(afterDragBypass))

            askedWaypoints.clear()
            controller.useDirectRoute()
            advanceUntilIdle()

            val afterDirect = requireNotNull(controller.directions.value)
            assertTrue(afterDirect.userChoseDirect)
            assertTrue(afterDirect.bypassPoints.isEmpty())
            assertEquals(1, afterDirect.throughPoints.size)
            assertEquals(draggedDirect, (afterDirect.status as RouteStatus.Found).route)
            assertEquals(1, askedWaypoints.size)
            assertEquals(1, askedWaypoints.single().count { it.through })
        }

    @Test
    fun rerouteKeepingUnpassedBypassPointsKeepsBypassLineAndUseDirectRouteWorks() =
        runTest {
            val zone = boxZone("test:berlin-reroute", "Berlin", 13.30, 52.48, 13.45, 52.54)
            val start = GeoPoint(52.56, 13.41)
            val end = GeoPoint(52.46, 13.41)
            val direct = Route(listOf(start, GeoPoint(52.51, 13.37), end), seconds = 2_460.0, meters = 32_000.0)
            val bypassNorth =
                Route(
                    listOf(start, GeoPoint(52.56, 13.37), GeoPoint(52.56, 13.50), GeoPoint(52.46, 13.50), end),
                    seconds = 3_360.0,
                    meters = 41_000.0,
                )
            val reroutedDirect = Route(listOf(GeoPoint(52.577, 13.415), GeoPoint(52.51, 13.37), end), seconds = 2_300.0, meters = 30_000.0)
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        val through = waypoints.firstOrNull { it.through }?.point
                        val from = waypoints.first().point
                        val avoidsBox = through != null && (through.lat >= 52.545 || through.lon >= 13.455)
                        val r =
                            when {
                                through != null && avoidsBox && from == start -> {
                                    bypassNorth
                                }

                                through != null && avoidsBox -> {
                                    Route(
                                        listOf(from, through, GeoPoint(52.56, 13.50), GeoPoint(52.46, 13.50), end),
                                        2_900.0,
                                        35_000.0,
                                    )
                                }

                                from == start -> {
                                    direct
                                }

                                else -> {
                                    reroutedDirect
                                }
                            }
                        return RouteAnswer.Found(r, "https://v.test")
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zone) },
                    nowAtPoint = { weekdayMorning },
                    timeSource = testScheduler.timeSource,
                )
            controller.start("osm:node/reroute", end, start)
            advanceUntilIdle()
            controller.startGuidance(start, placeName = "SE Berlin")
            advanceUntilIdle()

            // Off-route BEFORE passing bypass point -> bypassPoints stays, emissionBypass must stay too.
            controller.guide(GeoPoint(52.575, 13.41))
            controller.guide(GeoPoint(52.577, 13.415))
            advanceUntilIdle()

            val afterReroute = requireNotNull(controller.directions.value)
            assertEquals(1, afterReroute.bypassPoints.size)
            val rerouteBypass = requireNotNull(afterReroute.emissionBypass)
            assertTrue(rerouteBypass.taken)
            assertEquals("Avoids Berlin zone", emissionBypassSummaryText(rerouteBypass))

            controller.endGuidance()
            advanceUntilIdle()
            controller.useDirectRoute()
            advanceUntilIdle()

            val afterDirect = requireNotNull(controller.directions.value)
            assertTrue(afterDirect.userChoseDirect)
            assertTrue(afterDirect.bypassPoints.isEmpty())
            assertTrue(afterDirect.emissionZones.any { it.severity == EmissionZoneSeverity.Blocked })
        }

    @Test
    fun optimizeStopsExcludesBypassPointsFromRequestAndRecomputesBypassAfterReordering() =
        runTest {
            val zone = boxZone("test:opt-zone", "Berlin", 13.30, 52.48, 13.45, 52.54)
            val start = GeoPoint(52.56, 13.41)
            val stopA = RouteStop(placeUri = "osm:node/a", point = GeoPoint(52.45, 13.27), name = "Stop A")
            val stopB = RouteStop(placeUri = "osm:node/b", point = GeoPoint(52.57, 13.48), name = "Stop B")
            val stopC = RouteStop(placeUri = "osm:node/c", point = GeoPoint(52.44, 13.49), name = "Stop C")
            val end = GeoPoint(52.46, 13.41)
            val directInitial = Route(listOf(start, stopA.point, stopB.point, stopC.point, end), 2_400.0, 32_000.0)
            val bypassInitial =
                Route(
                    listOf(
                        start,
                        GeoPoint(52.56, 13.28),
                        stopA.point,
                        GeoPoint(52.44, 13.27),
                        GeoPoint(52.44, 13.50),
                        stopB.point,
                        stopC.point,
                        end,
                    ),
                    3_000.0,
                    38_000.0,
                )
            val directReordered = Route(listOf(start, stopB.point, stopA.point, stopC.point, end), 2_200.0, 30_000.0)
            val bypassReordered =
                Route(listOf(start, stopB.point, GeoPoint(52.56, 13.28), stopA.point, stopC.point, end), 2_800.0, 36_000.0)
            val optimizedInputPoints = mutableListOf<List<GeoPoint>>()
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting, OptimizedRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ) = RouteAnswer.Found(directInitial, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ) = RouteAnswer.Found(directInitial, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        val hasThrough = waypoints.any { it.through }
                        val firstStop = waypoints.filter { !it.through }.getOrNull(1)?.point
                        val r =
                            when {
                                firstStop == stopB.point && hasThrough -> bypassReordered
                                firstStop == stopB.point -> directReordered
                                hasThrough -> bypassInitial
                                else -> directInitial
                            }
                        return RouteAnswer.Found(r, "https://v.test")
                    }

                    override suspend fun optimizeRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): OptimizedRouteAnswer = optimizeRoute(points, mode, VehicleProfile.Default)

                    override suspend fun optimizeRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): OptimizedRouteAnswer {
                        optimizedInputPoints += points
                        return OptimizedRouteAnswer.Found(directReordered, listOf(1, 0, 2), "https://v.test")
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zone) },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/opt", end, start)
            advanceUntilIdle()
            controller.addStop(stopA)
            controller.addStop(stopB)
            controller.addStop(stopC)
            advanceUntilIdle()
            assertEquals(
                1,
                controller.directions.value
                    ?.bypassPoints
                    ?.size,
            )

            var callbackChanged: Boolean? = null
            controller.optimizeStops { _, changed -> callbackChanged = changed }
            advanceUntilIdle()

            assertEquals(true, callbackChanged)
            assertEquals(listOf(start, stopA.point, stopB.point, stopC.point, end), optimizedInputPoints.single())
            val afterOpt = requireNotNull(controller.directions.value)
            assertEquals(listOf(stopB, stopA, stopC), afterOpt.stops)
            assertEquals(bypassReordered, (afterOpt.status as RouteStatus.Found).route)
            assertEquals(1, afterOpt.bypassPoints.size)
            assertEquals(true, afterOpt.emissionBypass?.taken)
            assertTrue(afterOpt.emissionZones.none { it.severity == EmissionZoneSeverity.Blocked })

            // Already in best order with a dragged through point must also preserve bypassPoints and emissionBypass.
            controller.addThroughPoint(GeoPoint(52.56, 13.28), GeoPoint(52.565, 13.30))
            advanceUntilIdle()
            val draggedBeforeNoopOpt = requireNotNull(controller.directions.value)
            assertEquals(1, draggedBeforeNoopOpt.throughPoints.size)
            assertEquals(1, draggedBeforeNoopOpt.bypassPoints.size)
            var noopChanged: Boolean? = null
            val sameOrderRouting =
                object : Routing by fakeRouting, AlternativeRouting by fakeRouting, WaypointRouting by fakeRouting, OptimizedRouting {
                    override suspend fun optimizeRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ) = optimizeRoute(points, mode, VehicleProfile.Default)

                    override suspend fun optimizeRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ) = OptimizedRouteAnswer.Found(directReordered, listOf(0, 1, 2), "https://v.test")
                }
            // Verify directly via controller when optimizeRoute returns identity order [0,1,2].
            val noopCtrl =
                DirectionsController(
                    routing = sameOrderRouting,
                    scope = this,
                    vehicle = { euro4Diesel },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zone) },
                    nowAtPoint = { weekdayMorning },
                )
            noopCtrl.start("osm:node/opt-noop", end, start)
            advanceUntilIdle()
            noopCtrl.addStop(stopB)
            noopCtrl.addStop(stopA)
            noopCtrl.addStop(stopC)
            advanceUntilIdle()
            noopCtrl.addThroughPoint(GeoPoint(52.56, 13.28), GeoPoint(52.565, 13.30))
            advanceUntilIdle()
            assertEquals(
                1,
                noopCtrl.directions.value
                    ?.bypassPoints
                    ?.size,
            )
            noopCtrl.optimizeStops { _, changed -> noopChanged = changed }
            advanceUntilIdle()
            assertEquals(false, noopChanged)
            assertEquals(
                1,
                noopCtrl.directions.value
                    ?.throughPoints
                    ?.size,
            )
            assertEquals(
                1,
                noopCtrl.directions.value
                    ?.bypassPoints
                    ?.size,
            )
            assertNotNull(noopCtrl.directions.value?.emissionBypass)
        }

    @Test
    fun bypassCheckIncludesGermanStickersCritAirNoneSpanishDgtNoneAndFuelOnlyZevWhileEmptyStaysFast() =
        runTest {
            val start = GeoPoint(52.56, 13.41)
            val end = GeoPoint(52.46, 13.41)
            val direct = Route(listOf(start, GeoPoint(52.51, 13.37), end), seconds = 2_400.0, meters = 30_000.0)
            val bypass =
                Route(
                    listOf(start, GeoPoint(52.57, 13.37), GeoPoint(52.57, 13.50), GeoPoint(52.46, 13.50), end),
                    seconds = 3_000.0,
                    meters = 36_000.0,
                )

            val polyLine = "P\t13.30,52.48,13.45,52.54\t13.30,52.48;13.45,52.48;13.45,52.54;13.30,52.54;13.30,52.48\n"
            val deGreenZone =
                EmissionZoneStore
                    .parse(
                        "Z\ttest:de\tDE\tBerlin\tlez\t\t\t\t\tde_green\t\t\t24/7\t\t\tTest\t2026-12-30\thttps://example.org/de\tDE\t\n" +
                            polyLine,
                    ).single()
            val frCritZone =
                EmissionZoneStore
                    .parse(
                        "Z\ttest:fr\tFR\tParis\tlez\t\t\t\t\tcrit_air:3\t\t\t24/7\t\t\tTest\t2026-12-30\thttps://example.org/fr\tFR\t\n" +
                            polyLine,
                    ).single()
            val esZbeZone =
                EmissionZoneStore
                    .parse(
                        "Z\ttest:es\tES\tMadrid\tlez\t\t5\t3\t\t\t\t\t24/7\t\t\tTest\t2026-12-30\thttps://example.org/es\tES\t\n" +
                            polyLine,
                    ).single()
            val esUnknownEcoZone =
                EmissionZoneStore
                    .parse(
                        "Z\tes:14021-zbe-cordoba\tES\tZBE Córdoba\tlez\tunknown\t\t\t\tes_dgt:ECO\t\t\t24/7\t\t\t" +
                            "Atlas ZBE + DGT\t2026-12-31\thttps://acire.cordoba.es/\tDGT ECO or 0 label required\t\n" +
                            polyLine,
                    ).single()
            val esZeroOnlyZone =
                EmissionZoneStore
                    .parse(
                        "Z\tes:07061-zbe-soller\tES\tZBE Sóller\tlez\t\t\t\t\tes_dgt:0\t\t\t24/7\t\t\t" +
                            "Atlas ZBE + DGT\t2026-12-31\thttps://example.org/soller\tDGT 0 label required\t\n" +
                            polyLine,
                    ).single()
            val zevZone =
                EmissionZoneStore
                    .parse(
                        "Z\ttest:zev\tNL\tZEV\tlez\tzero_emission\t\t\t\t\t\t\t24/7\t\t\t" +
                            "Test\t2026-12-30\thttps://example.org/zev\tZEV\t\n" +
                            polyLine,
                    ).single()

            // Empty vehicle keeps fast path: 0 zone loads and 0 bypass requests.
            var zonesReads = 0
            var waypointCalls = 0
            val routing =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        waypointCalls++
                        val through = waypoints.firstOrNull { it.through }?.point
                        val avoidsBox = through != null && (through.lat >= 52.545 || through.lon >= 13.455)
                        return RouteAnswer.Found(
                            if (avoidsBox) bypass else direct,
                            "https://v.test",
                        )
                    }
                }
            val emptyCtrl =
                DirectionsController(
                    routing = routing,
                    scope = this,
                    vehicle = { VehicleProfile.Default },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = {
                        zonesReads++
                        listOf(deGreenZone)
                    },
                    nowAtPoint = { weekdayMorning },
                )
            emptyCtrl.start("osm:node/empty", end, start)
            advanceUntilIdle()
            assertEquals(1, zonesReads)
            assertEquals(0, waypointCalls)
            assertFalse(VehicleProfile.Default.canBeBlockedByEmissionZone())
            assertFalse(VehicleProfile(spanishDgtLabel = SpanishDgtLabel.Zero).canBeBlockedByEmissionZone())
            // A petrol car with the 0 label and no emission class cannot be blocked: no zones to load.
            assertFalse(VehicleProfile(fuelOrPlug = "fuel:octane_95", spanishDgtLabel = SpanishDgtLabel.Zero).canBeBlockedByEmissionZone())
            assertFalse(
                VehicleProfile(germanPlate = GermanPlate.Electric, germanSticker = GermanSticker.Yellow).canBeBlockedByEmissionZone(),
            )

            suspend fun assertProfileBypasses(
                profile: VehicleProfile,
                zone: EmissionZone,
                tag: String,
            ) {
                waypointCalls = 0
                val ctrl =
                    DirectionsController(
                        routing = routing,
                        scope = this,
                        vehicle = { profile },
                        work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                        emissionZonesProvider = { listOf(zone) },
                        nowAtPoint = { weekdayMorning },
                    )
                ctrl.start("osm:node/$tag", end, start)
                advanceUntilIdle()
                assertTrue(waypointCalls > 0, "$tag should search for bypass")
                assertEquals(
                    true,
                    ctrl.directions.value
                        ?.emissionBypass
                        ?.taken,
                    "$tag should take bypass",
                )
            }

            assertProfileBypasses(VehicleProfile(germanSticker = GermanSticker.Yellow), deGreenZone, "de-yellow")
            assertProfileBypasses(VehicleProfile(germanSticker = GermanSticker.Red), deGreenZone, "de-red")
            assertProfileBypasses(VehicleProfile(germanSticker = GermanSticker.None), deGreenZone, "de-none")
            assertProfileBypasses(VehicleProfile(critAirSticker = CritAirSticker.None), frCritZone, "crit-none")
            assertProfileBypasses(VehicleProfile(spanishDgtLabel = SpanishDgtLabel.None), esZbeZone, "es-none")
            assertProfileBypasses(
                VehicleProfile(fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6, spanishDgtLabel = SpanishDgtLabel.None),
                esUnknownEcoZone,
                "es-eco-unknown-none",
            )
            assertProfileBypasses(
                VehicleProfile(fuelOrPlug = "socket:type2_combo", spanishDgtLabel = SpanishDgtLabel.None),
                esUnknownEcoZone,
                "es-plug-eco-unknown-none",
            )
            assertProfileBypasses(
                VehicleProfile(fuelOrPlug = "socket:type2_combo", spanishDgtLabel = SpanishDgtLabel.None),
                esZbeZone,
                "es-plug-none",
            )
            assertProfileBypasses(
                VehicleProfile(fuelOrPlug = "socket:type2_combo", spanishDgtLabel = SpanishDgtLabel.Eco),
                esZeroOnlyZone,
                "es-plug-zero-only-eco",
            )
            assertProfileBypasses(
                VehicleProfile(fuelOrPlug = "socket:type2_combo", spanishDgtLabel = SpanishDgtLabel.B),
                esZeroOnlyZone,
                "es-plug-zero-only-b",
            )
            assertProfileBypasses(
                VehicleProfile(spanishDgtLabel = SpanishDgtLabel.C),
                esZeroOnlyZone,
                "es-no-fuel-zero-only-c",
            )
            // Cádiz's ECO phase is in Atlas ZBE's warning phase: an explicit None is a Check there, so the
            // route stays as asked and no detour is searched. Its flags come from the bundled file.
            val cadizEcoPhase = bundledZones.first { it.id == "es:11012-zbe-cadiz#2" }
            val cadizFlags =
                listOfNotNull(
                    "permit_non_compliant".takeIf { cadizEcoPhase.permitNonCompliantOnly },
                    "unknown".takeIf { cadizEcoPhase.unknownRule },
                ).joinToString(",")
            val esWarningPhaseEcoZone =
                EmissionZoneStore
                    .parse(
                        "Z\tes:11012-zbe-cadiz#2\tES\tZBE Cádiz\tlez\t$cadizFlags\t\t\t\tes_dgt:ECO\t\t\t24/7\t\t\t" +
                            "Atlas ZBE + DGT\t2026-12-31\thttps://example.org/cadiz\t${cadizEcoPhase.ruleNote}\t\n" +
                            polyLine,
                    ).single()
            val warningPhaseProfiles =
                listOf(
                    VehicleProfile(fuelOrPlug = "fuel:octane_95", emissionClass = EmissionClass.Euro6),
                    VehicleProfile(fuelOrPlug = "socket:type2_combo"),
                ).map { it.copy(spanishDgtLabel = SpanishDgtLabel.None) }
            for (profile in warningPhaseProfiles) {
                waypointCalls = 0
                val ctrl =
                    DirectionsController(
                        routing = routing,
                        scope = this,
                        vehicle = { profile },
                        work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                        emissionZonesProvider = { listOf(esWarningPhaseEcoZone) },
                        nowAtPoint = { weekdayMorning },
                    )
                ctrl.start("osm:node/es-warning-phase", end, start)
                advanceUntilIdle()
                assertEquals(0, waypointCalls, "profile=$profile")
                assertNull(ctrl.directions.value?.emissionBypass, "profile=$profile")
                assertEquals(
                    listOf(EmissionZoneSeverity.Check),
                    ctrl.directions.value
                        ?.emissionZones
                        .orEmpty()
                        .map { it.severity },
                    "profile=$profile",
                )
            }
            assertProfileBypasses(VehicleProfile(fuelOrPlug = "fuel:diesel"), zevZone, "diesel-zev")
            assertProfileBypasses(VehicleProfile(fuelOrPlug = "fuel:octane_95"), zevZone, "petrol-zev")
            assertProfileBypasses(VehicleProfile(fuelOrPlug = "fuel:lpg"), zevZone, "gas-zev")
        }

    @Test
    fun vehicleChangedWhileAskingRestartsInsteadOfApplyingOldVehiclesDetour() =
        runTest {
            val zone = boxZone("test:race", "Berlin", 13.30, 52.48, 13.45, 52.54)
            val start = GeoPoint(52.56, 13.41)
            val end = GeoPoint(52.46, 13.41)
            val direct = Route(listOf(start, GeoPoint(52.51, 13.37), end), seconds = 2_400.0, meters = 30_000.0)
            val bypass =
                Route(
                    listOf(start, GeoPoint(52.57, 13.37), GeoPoint(52.57, 13.50), GeoPoint(52.46, 13.50), end),
                    seconds = 3_000.0,
                    meters = 36_000.0,
                )
            var currentVehicle = euro4Diesel
            val firstBypassHold = CompletableDeferred<Unit>()
            var altCalls = 0
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ): RouteAnswer {
                        altCalls++
                        return RouteAnswer.Found(direct, "https://v.test")
                    }

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        firstBypassHold.await()
                        val through = waypoints.firstOrNull { it.through }?.point
                        val avoidsBox = through != null && (through.lat >= 52.545 || through.lon >= 13.455)
                        return RouteAnswer.Found(
                            if (avoidsBox) bypass else direct,
                            "https://v.test",
                        )
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { currentVehicle },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zone) },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/race", end, start)
            testScheduler.runCurrent()

            // Upgrade vehicle while the bypass search for euro4Diesel is suspended.
            currentVehicle = euro6Diesel
            controller.onVehicleChanged(euro6Diesel)
            firstBypassHold.complete(Unit)
            advanceUntilIdle()

            assertEquals(2, altCalls)
            val finalDir = requireNotNull(controller.directions.value)
            assertEquals(direct, (finalDir.status as RouteStatus.Found).route)
            assertNull(finalDir.emissionBypass)
            assertTrue(finalDir.bypassPoints.isEmpty())
            assertTrue(finalDir.emissionZones.none { it.severity == EmissionZoneSeverity.Blocked })
        }

    @Test
    fun rerouteSlowDetourUpdatesRoutesForUseDetourAndKeepsActiveBypassPointsOnFailure() =
        runTest {
            val zone = boxZone("test:slow-reroute", "Berlin", 13.30, 52.48, 13.45, 52.54)
            val start = GeoPoint(52.56, 13.41)
            val offStart = GeoPoint(52.575, 13.415)
            val end = GeoPoint(52.46, 13.41)
            val direct = Route(listOf(start, GeoPoint(52.51, 13.37), end), seconds = 1_000.0, meters = 20_000.0)
            val reroutedDirect = Route(listOf(offStart, GeoPoint(52.51, 13.37), end), seconds = 1_000.0, meters = 20_000.0)
            val slowBypass =
                Route(
                    listOf(offStart, GeoPoint(52.57, 13.37), GeoPoint(52.57, 13.50), GeoPoint(52.46, 13.50), end),
                    seconds = 2_000.0,
                    meters = 40_000.0,
                )
            var currentVehicle = euro6Diesel
            var failNextRoute = false
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        if (failNextRoute) return RouteAnswer.Unreachable
                        val through = waypoints.firstOrNull { it.through }?.point
                        val from = waypoints.first().point
                        val r =
                            if (through != null && (through.lat >= 52.545 || through.lon >= 13.455)) {
                                slowBypass
                            } else if (from == start) {
                                direct
                            } else {
                                reroutedDirect
                            }
                        return RouteAnswer.Found(r, "https://v.test")
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { currentVehicle },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zone) },
                    nowAtPoint = { weekdayMorning },
                    timeSource = testScheduler.timeSource,
                )
            controller.start("osm:node/slow", end, start)
            advanceUntilIdle()
            controller.startGuidance(start, placeName = "SE Berlin")
            advanceUntilIdle()

            // Downgrade vehicle, then trigger off-route reroute where detour is > 1.5x (offered, not taken).
            currentVehicle = euro4Diesel
            controller.onVehicleChanged(euro4Diesel)
            controller.guide(GeoPoint(52.572, 13.412))
            controller.guide(offStart)
            advanceUntilIdle()

            controller.endGuidance()
            advanceUntilIdle()
            val afterEnd = requireNotNull(controller.directions.value)
            assertEquals(false, afterEnd.emissionBypass?.taken)
            // Tapping "Use detour" must switch to slowBypass (previously no-op because routes only had size 1).
            controller.useEmissionBypass()
            advanceUntilIdle()
            val afterBypass = requireNotNull(controller.directions.value)
            assertEquals(slowBypass, (afterBypass.status as RouteStatus.Found).route)
            assertEquals(true, afterBypass.emissionBypass?.taken)

            // If useDirectRoute() while guiding fails with Unreachable, bypassPoints and emissionBypass stay intact.
            controller.startGuidance(offStart, placeName = "SE Berlin")
            advanceUntilIdle()
            failNextRoute = true
            controller.useDirectRoute()
            advanceUntilIdle()
            val afterFailedDirect = requireNotNull(controller.directions.value)
            assertEquals(1, afterFailedDirect.bypassPoints.size)
            assertEquals(true, afterFailedDirect.emissionBypass?.taken)
            assertFalse(afterFailedDirect.userChoseDirect)
        }

    @Test
    fun vehicleChangeWithDraggedThroughPointKeepsBypassWhenStillBlockedAndClearsWhenCompliant() =
        runTest {
            val zone = boxZone("test:drag-veh", "Berlin", 13.30, 52.48, 13.45, 52.54)
            val start = GeoPoint(52.56, 13.41)
            val end = GeoPoint(52.46, 13.41)
            val direct = Route(listOf(start, GeoPoint(52.51, 13.37), end), seconds = 2_460.0, meters = 32_000.0)
            val bypassNorth =
                Route(
                    listOf(start, GeoPoint(52.56, 13.37), GeoPoint(52.56, 13.50), GeoPoint(52.46, 13.50), end),
                    seconds = 3_360.0,
                    meters = 41_000.0,
                )
            val draggedBypass =
                Route(
                    listOf(start, GeoPoint(52.56, 13.37), GeoPoint(52.57, 13.45), GeoPoint(52.56, 13.50), GeoPoint(52.46, 13.50), end),
                    seconds = 3_540.0,
                    meters = 43_000.0,
                )
            val draggedDirect =
                Route(listOf(start, GeoPoint(52.57, 13.45), GeoPoint(52.51, 13.37), end), seconds = 2_700.0, meters = 35_000.0)
            var activeVehicle = euro4Diesel
            val fakeRouting =
                object : Routing, AlternativeRouting, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWithAlternatives(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        maxAlternatives: Int,
                    ) = RouteAnswer.Found(direct, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer {
                        val throughCount = waypoints.count { it.through }
                        val hasBypassPt = waypoints.any { it.through && it.point.lat < 52.565 }
                        val hasUserDrag = waypoints.any { it.through && it.point.lat >= 52.565 }
                        val r =
                            when {
                                throughCount >= 2 || (hasBypassPt && hasUserDrag) -> draggedBypass
                                hasUserDrag -> draggedDirect
                                hasBypassPt -> bypassNorth
                                else -> direct
                            }
                        return RouteAnswer.Found(r, "https://v.test")
                    }
                }
            val controller =
                DirectionsController(
                    routing = fakeRouting,
                    scope = this,
                    vehicle = { activeVehicle },
                    work = coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { listOf(zone) },
                    nowAtPoint = { weekdayMorning },
                )
            controller.start("osm:node/dragveh", end, start)
            advanceUntilIdle()
            controller.addThroughPoint(GeoPoint(52.56, 13.44), GeoPoint(52.57, 13.45))
            advanceUntilIdle()
            assertEquals(
                1,
                controller.directions.value
                    ?.bypassPoints
                    ?.size,
            )

            // Changing to another blocked class (Euro 3) must NOT drop the bypass or lose bypassPoints.
            val euro3Diesel = euro4Diesel.copy(emissionClass = EmissionClass.Euro3)
            activeVehicle = euro3Diesel
            controller.onVehicleChanged(euro3Diesel)
            advanceUntilIdle()
            val afterEuro3 = requireNotNull(controller.directions.value)
            assertEquals(draggedBypass, (afterEuro3.status as RouteStatus.Found).route)
            assertEquals(1, afterEuro3.bypassPoints.size)
            assertEquals(1, afterEuro3.throughPoints.size)
            assertTrue(afterEuro3.emissionBypass?.taken == true)
            assertTrue(afterEuro3.emissionZones.none { it.severity == EmissionZoneSeverity.Blocked })

            // Upgrading to compliant Euro 6 must switch back to draggedDirect while keeping the dragged point.
            activeVehicle = euro6Diesel
            controller.onVehicleChanged(euro6Diesel)
            advanceUntilIdle()
            val afterEuro6 = requireNotNull(controller.directions.value)
            assertEquals(draggedDirect, (afterEuro6.status as RouteStatus.Found).route)
            assertTrue(afterEuro6.bypassPoints.isEmpty())
            assertEquals(1, afterEuro6.throughPoints.size)
            assertNull(afterEuro6.emissionBypass)
        }
}
