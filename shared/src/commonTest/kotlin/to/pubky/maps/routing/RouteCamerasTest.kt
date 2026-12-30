package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.readBundledAssetText
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteCamerasTest {
    // A straight road east along 47° N, about 1.5 km (0.02° of longitude).
    private val eastbound = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.01), GeoPoint(47.0, 8.02))

    private fun cameras(vararg lines: String): FixedCameras = parseFixedCameras("#\t2026-12-30\t${lines.size}\n" + lines.joinToString("\n"))

    private fun kindsOn(
        points: List<GeoPoint>,
        all: FixedCameras,
        zone: String? = "Europe/Berlin",
    ): List<CameraKind> = routeCameras(points, all) { zone }.cameras.map { it.kind }

    @Test
    fun parsesTheBuilderFormatAndSkipsBrokenLines() {
        val parsed =
            cameras(
                "C\tn:1\t47.00010\t8.00500\tspeed\t50\t\t\t",
                "C\tr:2\t47.00000\t8.01300\taverage_speed\t80\tt:90\t47.00000\t8.01900",
                "C\tn:3\tnot-a-number\t8.0\tspeed\t\t\t\t",
                "C\tn:4\t47.0\t8.0\tunknown_kind\t\t\t\t",
                "X\tsomething else",
            )
        assertEquals(2, parsed.size)
        assertEquals(90, parsed.travel[1])
        assertEquals(8.019, parsed.endLon[1], 1e-9)
    }

    @Test
    fun aCameraBesideTheRoadCountsAndOneOnAnotherRoadDoesNot() {
        val all =
            cameras(
                // 11 m north of the road, no direction: counts.
                "C\tn:1\t47.00010\t8.00500\tspeed\t50\t\t\t",
                // 111 m north: a parallel road or a side street.
                "C\tn:2\t47.00100\t8.00900\tspeed\t50\t\t\t",
            )
        assertEquals(listOf(CameraKind.Speed), kindsOn(eastbound, all))
    }

    @Test
    fun aCameraForTheOtherCarriagewayDoesNotCount() {
        val all = cameras("C\tr:1\t47.00000\t8.00700\tspeed\t50\tt:270\t\t")
        assertEquals(emptyList(), kindsOn(eastbound, all))
        assertEquals(listOf(CameraKind.Speed), kindsOn(eastbound.reversed(), all))
    }

    @Test
    fun aDirectionTagCountsEitherWayAlongItsAxisButNotAcross() {
        val all =
            cameras(
                "C\tn:1\t47.00000\t8.01100\tred_light\t\tn:270\t\t",
                "C\tn:2\t47.00000\t8.01200\tspeed\t\tn:0\t\t",
            )
        assertEquals(listOf(CameraKind.RedLight), kindsOn(eastbound, all))
        assertEquals(listOf(CameraKind.RedLight), kindsOn(eastbound.reversed(), all))
    }

    @Test
    fun anAverageSpeedSectionCountsOnlyWhenTheRouteReachesItsEnd() {
        val all =
            cameras(
                "C\tr:1\t47.00000\t8.01300\taverage_speed\t80\tt:90\t47.00000\t8.01900",
                "C\tr:2\t47.00000\t8.01400\taverage_speed\t80\tt:90\t47.00000\t8.03000",
            )
        val found = routeCameras(eastbound, all) { null }.cameras
        assertEquals(1, found.size)
        assertEquals(8.013, found.single().point.lon, 1e-9)
    }

    @Test
    fun aWindingSectionCountsWhateverItsStartToEndBearingButNotDrivenBackwards() {
        // The section's stored bearing points north (start to end), the road at its entry goes east.
        val all = cameras("C\tr:1\t47.00000\t8.00500\taverage_speed\t80\tt:0\t47.00000\t8.01500")
        assertEquals(listOf(CameraKind.AverageSpeed), kindsOn(eastbound, all))
        assertEquals(emptyList(), kindsOn(eastbound.reversed(), all))
    }

    @Test
    fun aCameraJustPastATurnOnTheRoadStraightOnDoesNotCount() {
        // North for about 1.1 km, then east at the corner (47.01, 8.0).
        val turning = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.01, 8.0), GeoPoint(47.01, 8.02))
        val all =
            cameras(
                // 20 m north of the corner, checking northbound traffic on the road straight on.
                "C\tr:1\t47.01018\t8.00000\tspeed\t\tt:0\t\t",
                // 8 m out from the corner on its outer side: on the route.
                "C\tn:2\t47.01005\t7.99993\tred_light\t\t\t\t",
            )
        assertEquals(listOf(CameraKind.RedLight), kindsOn(turning, all))
    }

    @Test
    fun camerasComeInRouteOrderWithTheirDistance() {
        val all =
            cameras(
                "C\tn:2\t47.00000\t8.01500\tspeed\t\t\t\t",
                "C\tn:1\t47.00000\t8.00500\tred_light\t\t\t\t",
            )
        val found = routeCameras(eastbound, all) { null }.cameras
        assertEquals(listOf(CameraKind.RedLight, CameraKind.Speed), found.map { it.kind })
        // 0.005° of longitude at 47° N is about 380 m.
        assertTrue(found.first().metersAlong in 370.0..390.0, "${found.first().metersAlong}")
    }

    @Test
    fun countryRulesHideSwitzerlandAndTurnFranceIntoDangerZones() {
        assertEquals(CameraCountryRule.Hide, cameraCountryRule("Europe/Zurich"))
        assertEquals(CameraCountryRule.DangerZone, cameraCountryRule("Europe/Paris"))
        assertEquals(CameraCountryRule.DangerZone, cameraCountryRule("Indian/Reunion"))
        assertEquals(CameraCountryRule.Show, cameraCountryRule("Europe/Berlin"))
        assertEquals(CameraCountryRule.Show, cameraCountryRule("Asia/Tokyo"))
        assertEquals(CameraCountryRule.Show, cameraCountryRule(null))

        val all = cameras("C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t")
        assertTrue(routeCameras(eastbound, all) { "Europe/Zurich" }.isEmpty)
    }

    @Test
    fun camerasInFranceCloserThanFourKilometresMakeOneDangerZone() {
        // About 15 km east along 47° N; cameras at about 0.4, 1.1 and 7.6 km.
        val long = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.2))
        val all =
            cameras(
                "C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t",
                "C\tn:2\t47.00000\t8.01500\tspeed\t\t\t\t",
                "C\tn:3\t47.00000\t8.10000\tspeed\t\t\t\t",
            )
        val found = routeCameras(long, all) { "Europe/Paris" }
        assertEquals(emptyList(), found.cameras)
        assertEquals(2, found.dangerZones)
    }

    @Test
    fun aRouteOverTheDateLineSkipsThatSegment() {
        val all = cameras("C\tn:1\t-16.50000\t179.99000\tspeed\t\t\t\t")
        val overTheLine = listOf(GeoPoint(-16.5, 179.98), GeoPoint(-16.5, -179.98))
        assertTrue(routeCameras(overTheLine, all) { null }.isEmpty)
    }

    @Test
    fun cameraLineNamesTheKindsAndDangerZones() {
        fun at(vararg kinds: CameraKind) = kinds.mapIndexed { i, k -> RouteCamera(k, GeoPoint(0.0, 0.0), i * 100.0) }
        assertNull(routeCameraLine(null))
        assertNull(routeCameraLine(RouteCameras(emptyList(), 0)))
        assertEquals("1 speed camera on the way", routeCameraLine(RouteCameras(at(CameraKind.Speed), 0)))
        assertEquals(
            "3 speed cameras on the way",
            routeCameraLine(RouteCameras(at(CameraKind.Speed, CameraKind.Speed, CameraKind.Speed), 0)),
        )
        assertEquals(
            "3 cameras on the way: 1 speed, 1 red light, 1 average speed",
            routeCameraLine(RouteCameras(at(CameraKind.AverageSpeed, CameraKind.RedLight, CameraKind.Speed), 0)),
        )
        assertEquals("2 danger zones on the way", routeCameraLine(RouteCameras(emptyList(), 2)))
        assertEquals("1 speed camera on the way · 1 danger zone", routeCameraLine(RouteCameras(at(CameraKind.Speed), 1)))
    }

    @Test
    fun theBundledFileCoversTheWorld() {
        registerTestSearchAssets()
        val all = parseFixedCameras(requireNotNull(readBundledAssetText("routing/cameras.tsv.gz")))
        assertTrue(all.size > 80_000, "${all.size} cameras")
        // Cameras near the centres of London, São Paulo, Sydney and Dubai.
        for ((lat, lon) in listOf(51.5 to -0.12, -23.55 to -46.63, -33.87 to 151.21, 25.2 to 55.27)) {
            val near = all.lat.indices.count { abs(all.lat[it] - lat) < 0.3 && abs(all.lon[it] - lon) < 0.3 }
            assertTrue(near > 10, "$near cameras near $lat,$lon")
        }
    }

    @Test
    fun aFoundCarRouteGetsItsCamerasAndAnotherModeDropsThem() =
        runTest {
            val route = Route(eastbound, seconds = 120.0, meters = 1_500.0)
            val routing =
                object : Routing {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")
                }
            var checks = 0
            val controller =
                DirectionsController(
                    routing = routing,
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { emptyList() },
                    camerasOnRoute = { r ->
                        checks++
                        routeCameras(r.points, cameras("C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t")) { "Europe/Berlin" }
                    },
                )
            controller.start("osm:node/1", eastbound.last(), eastbound.first())
            advanceUntilIdle()
            assertEquals("1 speed camera on the way", routeCameraLine(controller.directions.value?.cameras))
            assertEquals(1, checks)

            controller.selectMode(TravelMode.Walk)
            advanceUntilIdle()
            assertNull(controller.directions.value?.cameras)
        }

    private fun abs(x: Double) = kotlin.math.abs(x)
}
