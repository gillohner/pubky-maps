@file:OptIn(TestOnlyReset::class)

package to.pubky.maps.routing

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import to.pubky.maps.config.TestOnlyReset
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.readBundledAssetText
import to.pubky.maps.config.registerBundledAssets
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.search.registerTestSearchAssets
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.seconds

class RouteCamerasTest {
    // A straight road east along 47° N, about 1.5 km (0.02° of longitude).
    private val eastbound = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.01), GeoPoint(47.0, 8.02))

    // Synthetic complete borders in Antarctica for unit tests that verify non-border routes with country rules on.
    private val dummyBordersOutsideRoute: CameraBorders by lazy {
        requireNotNull(
            parseCameraBorders(
                "#\t2026-12-31\t250\n" +
                    listOf("CH", "LI", "DE", "FR").joinToString("\n") { iso ->
                        "B\t$iso\t-89.5,-89.5,-89.0,-89.0\n" +
                            "O\t-89.5,-89.5;-89.0,-89.5;-89.0,-89.0;-89.5,-89.0;-89.5,-89.5"
                    },
            ),
        )
    }

    private fun cameras(vararg lines: String): FixedCameras = parseFixedCameras("#\t2026-12-30\t${lines.size}\n" + lines.joinToString("\n"))

    private fun kindsOn(
        points: List<GeoPoint>,
        all: FixedCameras,
        followCountryRules: Boolean = true,
    ): List<CameraKind> = routeCameras(points, all, followCountryRules).cameras.map { it.kind }

    @Test
    fun parsesTheBuilderFormatAndSkipsBrokenLines() {
        val parsed =
            cameras(
                "C\tn:1\t47.00010\t8.00500\tspeed\t50\t\t\t\t",
                "C\tr:2\t47.00000\t8.01300\taverage_speed\t80\tt:90\t47.00000\t8.01900\t",
                "C\tn:3\tnot-a-number\t8.0\tspeed\t\t\t\t\t",
                "C\tn:4\t47.0\t8.0\tunknown_kind\t\t\t\t\t",
                "X\tsomething else",
            )
        assertEquals(2, parsed.size)
        assertEquals(90, parsed.travelAt(1))
        assertEquals(8.019, parsed.endLonAt(1), 1e-9)
    }

    @Test
    fun rowsMissingRuleColumnCountAsHiddenNotShown() {
        val all =
            cameras(
                // 9 columns (truncated before the 10th rule column) -> fails closed to Hide.
                "C\tn:1\t47.00000\t8.00500\tspeed\t50\t\t\t",
                // 8 columns (truncated before endLon and rule) -> fails closed to Hide.
                "C\tr:2\t47.00000\t8.01300\taverage_speed\t80\tt:90\t47.00000",
                // 7 columns (truncated before end coords and rule) -> fails closed to Hide.
                "C\tn:3\t47.00000\t8.01500\tspeed\t50\t",
            )
        assertEquals(3, all.size)
        assertEquals(CameraCountryRule.Hide, all.ruleAt(0))
        assertEquals(CameraCountryRule.Hide, all.ruleAt(1))
        assertEquals(CameraCountryRule.Hide, all.ruleAt(2))
        assertTrue(routeCameras(eastbound, all, followCountryRules = true).isEmpty)
        assertEquals(
            listOf(CameraKind.Speed, CameraKind.AverageSpeed, CameraKind.Speed),
            kindsOn(eastbound, all, followCountryRules = false),
        )
    }

    @Test
    fun aCameraBesideTheRoadCountsAndOneOnAnotherRoadDoesNot() {
        val all =
            cameras(
                // 11 m north of the road, no direction: counts.
                "C\tn:1\t47.00010\t8.00500\tspeed\t50\t\t\t\t",
                // 111 m north: a parallel road or a side street.
                "C\tn:2\t47.00100\t8.00900\tspeed\t50\t\t\t\t",
            )
        assertEquals(listOf(CameraKind.Speed), kindsOn(eastbound, all))
    }

    @Test
    fun aCameraForTheOtherCarriagewayDoesNotCount() {
        val all = cameras("C\tr:1\t47.00000\t8.00700\tspeed\t50\tt:270\t\t\t")
        assertEquals(emptyList(), kindsOn(eastbound, all))
        assertEquals(listOf(CameraKind.Speed), kindsOn(eastbound.reversed(), all))
    }

    @Test
    fun aDirectionTagCountsEitherWayAlongItsAxisButNotAcross() {
        val all =
            cameras(
                "C\tn:1\t47.00000\t8.01100\tred_light\t\tn:270\t\t\t",
                "C\tn:2\t47.00000\t8.01200\tspeed\t\tn:0\t\t\t",
            )
        assertEquals(listOf(CameraKind.RedLight), kindsOn(eastbound, all))
        assertEquals(listOf(CameraKind.RedLight), kindsOn(eastbound.reversed(), all))
    }

    @Test
    fun anAverageSpeedSectionCountsOnlyWhenTheRouteReachesItsEnd() {
        val all =
            cameras(
                "C\tr:1\t47.00000\t8.01300\taverage_speed\t80\tt:90\t47.00000\t8.01900\t",
                "C\tr:2\t47.00000\t8.01400\taverage_speed\t80\tt:90\t47.00000\t8.03000\t",
            )
        val found = routeCameras(eastbound, all).cameras
        assertEquals(1, found.size)
        assertEquals(8.013, found.single().point.lon, 1e-9)
    }

    @Test
    fun aWindingSectionCountsWhateverItsStartToEndBearingButNotDrivenBackwards() {
        // The section's stored bearing points north (start to end), the road at its entry goes east.
        val all = cameras("C\tr:1\t47.00000\t8.00500\taverage_speed\t80\tt:0\t47.00000\t8.01500\t")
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
                "C\tr:1\t47.01018\t8.00000\tspeed\t\tt:0\t\t\t",
                // 8 m out from the corner on its outer side: on the route.
                "C\tn:2\t47.01005\t7.99993\tred_light\t\t\t\t\t",
            )
        assertEquals(listOf(CameraKind.RedLight), kindsOn(turning, all))
    }

    @Test
    fun camerasComeInRouteOrderWithTheirDistance() {
        val all =
            cameras(
                "C\tn:2\t47.00000\t8.01500\tspeed\t\t\t\t\t",
                "C\tn:1\t47.00000\t8.00500\tred_light\t\t\t\t\t",
            )
        val found = routeCameras(eastbound, all).cameras
        assertEquals(listOf(CameraKind.RedLight, CameraKind.Speed), found.map { it.kind })
        // 0.005° of longitude at 47° N is about 380 m.
        assertTrue(found.first().metersAlong in 370.0..390.0, "${found.first().metersAlong}")
    }

    @Test
    fun countryRulesHideSwitzerlandAndLiechtensteinAndTurnFranceIntoDangerZones() {
        val all =
            cameras(
                "C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t\th",
                "C\tn:2\t47.00000\t8.01500\tspeed\t\t\t\t\tz",
                "C\tn:3\t47.00000\t8.01800\tspeed\t\t\t\t\t",
            )
        val enforced = routeCameras(eastbound, all, followCountryRules = true)
        assertEquals(1, enforced.cameras.size)
        assertEquals(
            8.018,
            enforced.cameras
                .single()
                .point.lon,
            1e-9,
        )
        assertEquals(1, enforced.dangerZones)

        val rulesOff = routeCameras(eastbound, all, followCountryRules = false)
        assertEquals(3, rulesOff.cameras.size)
        assertEquals(0, rulesOff.dangerZones)
    }

    @Test
    fun camerasInFranceCloserThanFourKilometresMakeOneDangerZone() {
        // About 15 km east along 47° N; cameras at about 0.4, 1.1 and 7.6 km.
        val long = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.2))
        val all =
            cameras(
                "C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t\tz",
                "C\tn:2\t47.00000\t8.01500\tspeed\t\t\t\t\tz",
                "C\tn:3\t47.00000\t8.10000\tspeed\t\t\t\t\tz",
            )
        val found = routeCameras(long, all, followCountryRules = true)
        assertEquals(emptyList(), found.cameras)
        assertEquals(2, found.dangerZones)
    }

    @Test
    fun directionlessAndOffsetCamerasStraightPastATurnDoNotCount() {
        // North to (47.01, 8.0), then east to (47.01, 8.02).
        val turning = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.01, 8.0), GeoPoint(47.01, 8.02))
        val all =
            cameras(
                // 20 m straight past the corner on the road straight on, with no direction: must not count.
                "C\tn:1\t47.01018\t8.00000\tspeed\t\t\t\t\t",
                // 20 m past the corner and 2 m east (raw > 0 on outgoing segment): must not count.
                "C\tn:2\t47.01018\t8.00003\tspeed\t\t\t\t\t",
                // 5 m west of incoming road, 15 m before the corner: still counts.
                "C\tn:3\t47.00986\t7.99993\tred_light\t\t\t\t\t",
            )
        assertEquals(listOf(CameraKind.RedLight), kindsOn(turning, all))
    }

    @Test
    fun cameraStraightPastExitRampForkDoesNotCount() {
        // North to gore point (47.01, 8.0), then 35 deg northeast ramp.
        val ramp = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.01, 8.0), GeoPoint(47.0116, 8.0016))
        val all = cameras("C\tn:1\t47.01018\t8.00000\tspeed\t\t\t\t\t")
        assertEquals(emptyList(), kindsOn(ramp, all))
    }

    @Test
    fun nearestSegmentDecidesForBridgeOrCrossRoadCamera() {
        // Route goes east along 47.00000, then turns north at 8.00200.
        // Camera at (47.00016, 8.00196) is ~18 m from eastbound segment (matching n:90)
        // but only ~3 m from the northbound segment (perpendicular to n:90).
        val route = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.002), GeoPoint(47.002, 8.002))
        val all = cameras("C\tn:1\t47.00016\t8.00196\tspeed\t\tn:90\t\t\t")
        assertEquals(emptyList(), kindsOn(route, all))
    }

    @Test
    fun roadSnappedRelationCameraRejectsParallelRoadAtFifteenMetres() {
        // 15 m north of eastbound: road-snapped t:90 (>10 m) must not count, while roadside node n:90 (<=25 m) counts.
        val all =
            cameras(
                "C\tr:1\t47.000135\t8.00500\tspeed\t\tt:90\t\t\t",
                "C\tn:2\t47.000135\t8.01500\tred_light\t\tn:90\t\t\t",
            )
        assertEquals(listOf(CameraKind.RedLight), kindsOn(eastbound, all))
    }

    @Test
    fun outAndBackOnSameRoadStillCountsOneWayCameraOnOutboundLeg() {
        val outAndBack = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.01), GeoPoint(47.0, 8.0))
        val all = cameras("C\tr:1\t47.00004\t8.00500\tspeed\t\tt:90\t\t\t")
        assertEquals(listOf(CameraKind.Speed), kindsOn(outAndBack, all))
    }

    @Test
    fun sharedEmptyAxesPairedEndBoundsAndAllFourAxesPreserved() {
        val parsed =
            cameras(
                "C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t\t",
                "C\tn:2\t47.00000\t8.00700\tspeed\t\t\t\t\t",
                "C\tr:3\t47.00000\t8.00900\taverage_speed\t80\tt:90\t47.00000\tbad\t",
                "C\tn:4\t47.00000\t8.01200\tred_light\t\tn:0,90,180,270\t\t\t",
            )
        assertSame(parsed.axes[0], parsed.axes[1])
        assertTrue(parsed.endLatAt(2).isNaN())
        assertTrue(parsed.endLonAt(2).isNaN())
        assertEquals(4, parsed.axes[3].size)
        // Broken endLon falls back to point camera matching facesRoute, rather than dropping r:3.
        assertEquals(listOf(CameraKind.Speed, CameraKind.Speed, CameraKind.AverageSpeed, CameraKind.RedLight), kindsOn(eastbound, parsed))
    }

    @Test
    fun fixedCameraStoreRemembersMissingAssetAndWorksWithoutTimeZones() =
        runTest {
            FixedCameraStore.clearForTest()
            try {
                var opens = 0
                registerBundledAssets {
                    opens++
                    null
                }
                assertNull(FixedCameraStore.load(Dispatchers.Unconfined))
                val afterFirst = opens
                assertTrue(afterFirst > 0)
                assertNull(FixedCameraStore.load(Dispatchers.Unconfined))
                assertEquals(afterFirst, opens)
            } finally {
                FixedCameraStore.clearForTest()
                registerTestSearchAssets()
            }
        }

    @Test
    fun bundledFileAppliesExactBorderAndLiechtensteinRulesWithoutTimeZonesLoaded() =
        runTest {
            registerTestSearchAssets()
            // Even when PlaceTimeZones has not loaded (Berlin falls back to Europe/Zurich, Réunion is null),
            // cameras carry exact rules from the bundled file itself.
            if (PlaceTimeZones.version.value == 0) {
                assertEquals(TimeZone.of("Europe/Zurich"), PlaceTimeZones.timeZoneAt(GeoPoint(52.52, 13.40)))
                assertNull(PlaceTimeZones.timeZoneAt(GeoPoint(-20.88, 55.45)))
            }
            val all = requireNotNull(FixedCameraStore.load(Dispatchers.Unconfined))
            assertTrue(all.size > 80_000, "${all.size} cameras")

            fun countRulesIn(
                s: Double,
                w: Double,
                n: Double,
                e: Double,
                rule: CameraCountryRule,
            ): Int =
                (0 until all.size).count { i ->
                    all.ruleAt(i) == rule && all.lat[i] in s..n && all.lon[i] in w..e
                }

            assertTrue(countRulesIn(47.50, 7.50, 47.62, 7.70, CameraCountryRule.Hide) >= 20, "Basel CH")
            assertTrue(countRulesIn(46.15, 6.05, 46.27, 6.26, CameraCountryRule.Hide) >= 50, "Geneva CH")
            assertTrue(countRulesIn(45.80, 8.98, 45.87, 9.08, CameraCountryRule.Hide) >= 2, "Chiasso CH")
            assertTrue(countRulesIn(47.62, 9.13, 47.68, 9.22, CameraCountryRule.Hide) >= 4, "Kreuzlingen CH")
            assertTrue(countRulesIn(48.52, 7.68, 48.63, 7.83, CameraCountryRule.DangerZone) >= 5, "Strasbourg FR")
            assertTrue(countRulesIn(50.58, 2.98, 50.70, 3.16, CameraCountryRule.DangerZone) >= 15, "Lille FR")
            assertTrue(countRulesIn(47.04, 9.46, 47.28, 9.64, CameraCountryRule.Hide) >= 5, "Liechtenstein LI")
            // French overseas departments (e.g. Réunion) carry DangerZone even with timezones unloaded.
            assertTrue(countRulesIn(-21.5, 55.0, -20.5, 56.0, CameraCountryRule.DangerZone) >= 1, "Réunion FR")
            assertTrue(countRulesIn(52.3, 13.0, 52.7, 13.8, CameraCountryRule.NoWarnings) >= 10, "Berlin DE")
            assertTrue(countRulesIn(48.10, 16.20, 48.30, 16.50, CameraCountryRule.Show) >= 5, "Vienna AT")

            // Direct route test across a Liechtenstein camera without PlaceTimeZones loaded.
            val liIdx =
                (0 until all.size).first { i ->
                    all.ruleAt(i) == CameraCountryRule.Hide && all.lat[i] in 47.04..47.28 && all.lon[i] in 9.46..9.64
                }
            val liCam = GeoPoint(all.lat[liIdx], all.lon[liIdx])
            val liRoute = listOf(GeoPoint(liCam.lat - 0.001, liCam.lon), GeoPoint(liCam.lat + 0.001, liCam.lon))
            assertTrue(routeCameras(liRoute, all, followCountryRules = true).isEmpty)
        }

    @Test
    fun guidanceKeepsCamerasAndReevaluatesOnRulesToggleAndReroute() =
        runTest {
            val route1 = Route(eastbound, seconds = 120.0, meters = 1_500.0)
            val route2 = Route(listOf(GeoPoint(47.005, 8.005), eastbound.last()), seconds = 100.0, meters = 1_200.0)
            var routeCalls = 0
            val routing =
                object : Routing {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        routeCalls++
                        return RouteAnswer.Found(if (routeCalls == 1) route1 else route2, "https://v.test")
                    }
                }
            val sample = cameras("C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t\th")
            var followRules = true
            var cameraChecks = 0
            val controller =
                DirectionsController(
                    routing = routing,
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { followRules },
                    camerasOnRoute = { r, rules ->
                        cameraChecks++
                        routeCameras(r.points, sample, rules)
                    },
                )
            controller.start("osm:node/1", eastbound.last(), eastbound.first())
            advanceUntilIdle()
            assertTrue(
                controller.directions.value
                    ?.cameras
                    ?.isEmpty == true,
            )
            assertEquals(1, cameraChecks)
            assertEquals(1, routeCalls)

            // Toggling Local rules off re-evaluates cameras without re-routing.
            followRules = false
            controller.onCameraRulesChanged(false)
            advanceUntilIdle()
            assertEquals("1 speed camera on the way", routeCameraLine(controller.directions.value?.cameras))
            assertEquals(2, cameraChecks)
            assertEquals(1, routeCalls)

            // Starting guidance keeps the evaluated cameras and re-evaluates on rules toggle and reroute.
            controller.startGuidance(eastbound.first())
            advanceUntilIdle()
            assertEquals("1 speed camera on the way", routeCameraLine(controller.directions.value?.cameras))
            followRules = true
            controller.onCameraRulesChanged(true)
            advanceUntilIdle()
            assertTrue(
                controller.directions.value
                    ?.cameras
                    ?.isEmpty == true,
            )
            val checksBeforeReroute = cameraChecks
            controller.guide(GeoPoint(47.005, 8.005))
            controller.guide(GeoPoint(47.006, 8.005))
            advanceUntilIdle()
            assertEquals(checksBeforeReroute + 1, cameraChecks)

            // Ending guidance keeps the active route's camera count on the planned route.
            controller.endGuidance()
            advanceUntilIdle()
            assertTrue(
                controller.directions.value
                    ?.cameras
                    ?.isEmpty == true,
            )
        }

    @Test
    fun onCameraRulesChangedClearsPreviousCamerasImmediatelyWhileReevaluating() =
        runTest {
            val route = Route(eastbound, seconds = 120.0, meters = 1_500.0)
            val routing =
                object : Routing {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")
                }
            val sample = cameras("C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t\th")
            var gate: CompletableDeferred<RouteCameras?>? = null
            val controller =
                DirectionsController(
                    routing = routing,
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { false },
                    camerasOnRoute = { r, rules ->
                        val activeGate = gate
                        if (activeGate != null) activeGate.await() else routeCameras(r.points, sample, rules)
                    },
                )
            controller.start("osm:node/1", eastbound.last(), eastbound.first())
            advanceUntilIdle()
            assertEquals("1 speed camera on the way", routeCameraLine(controller.directions.value?.cameras))

            // Switching Local rules on while the new check is pending (or returns null) must clear the old line immediately.
            val pending = CompletableDeferred<RouteCameras?>()
            gate = pending
            controller.onCameraRulesChanged(true)
            assertNull(controller.directions.value?.cameras)
            runCurrent()
            assertNull(controller.directions.value?.cameras)
            pending.complete(null)
            advanceUntilIdle()
            assertNull(controller.directions.value?.cameras)
        }

    @Test
    fun onCameraRulesChangedOffMidGuidanceSurfacesHiddenWarningsImmediately() =
        runTest {
            val route = Route(eastbound, seconds = 60.0, meters = 1_500.0)
            val routing =
                object : Routing {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")
                }
            val sample = cameras("C\tn:1\t47.00000\t8.00500\tspeed\t50\t\t\t\th")
            var followRules = true
            val controller =
                DirectionsController(
                    routing = routing,
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { followRules },
                    cameraWarnings = { true },
                    camerasOnRoute = { r, rules -> routeCameras(r.points, sample, rules) },
                )
            controller.start("osm:node/1", eastbound.last(), eastbound.first())
            advanceUntilIdle()
            assertTrue(
                controller.directions.value
                    ?.cameras
                    ?.isEmpty == true,
            )

            controller.startGuidance(GeoPoint(47.00000, 8.00300))
            advanceUntilIdle()
            assertNull(controller.directions.value?.cameraWarning)

            followRules = false
            controller.onCameraRulesChanged(false)
            advanceUntilIdle()
            assertNotNull(controller.directions.value?.cameraWarning)
            assertEquals("1 speed camera on the way", routeCameraLine(controller.directions.value?.cameras))
        }

    @Test
    fun dragRequestAndFailureRestoreClearPreviousCamerasWhenRuleChanges() =
        runTest {
            val baseRoute = Route(eastbound, seconds = 120.0, meters = 1_500.0)
            val sample = cameras("C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t\th")
            var followRules = false
            var routeGate: CompletableDeferred<RouteAnswer>? = null
            var cameraGate: CompletableDeferred<RouteCameras?>? = null
            val routing =
                object : Routing, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(baseRoute, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer = routeGate?.await() ?: RouteAnswer.Found(baseRoute, "https://v.test")
                }
            val controller =
                DirectionsController(
                    routing = routing,
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { followRules },
                    camerasOnRoute = { r, rules ->
                        val activeGate = cameraGate
                        if (activeGate != null) activeGate.await() else routeCameras(r.points, sample, rules)
                    },
                )
            controller.start("osm:node/1", eastbound.last(), eastbound.first())
            advanceUntilIdle()
            assertEquals("1 speed camera on the way", routeCameraLine(controller.directions.value?.cameras))

            // Start a route drag: cameras must be cleared immediately in asked (RouteStatus.Finding).
            val pendingDrag = CompletableDeferred<RouteAnswer>()
            routeGate = pendingDrag
            lateinit var outcome: RouteDragEditOutcome
            controller.addThroughPoint(GeoPoint(47.001, 8.01)) { outcome = it }
            assertNull(controller.directions.value?.cameras)

            // Switch the country rule on while the drag request is still in flight.
            followRules = true
            controller.onCameraRulesChanged(true)

            // Drag fails and restores the previous route while camera re-evaluation is pending, then returns null.
            val pendingCameras = CompletableDeferred<RouteCameras?>()
            cameraGate = pendingCameras
            pendingDrag.complete(RouteAnswer.Unreachable)
            runCurrent()
            assertIs<RouteDragEditOutcome.KeptPrevious>(outcome)
            assertNull(controller.directions.value?.cameras)

            pendingCameras.complete(null)
            advanceUntilIdle()
            assertNull(controller.directions.value?.cameras)

            // Another failed drag with camerasOnRoute returning filtered empty keeps old Swiss cameras hidden.
            cameraGate = null
            val secondDrag = CompletableDeferred<RouteAnswer>()
            routeGate = secondDrag
            controller.addThroughPoint(GeoPoint(47.001, 8.01)) {}
            assertNull(controller.directions.value?.cameras)
            secondDrag.complete(RouteAnswer.NoRoute(NoRouteReason.NoRoadNear))
            advanceUntilIdle()
            assertTrue(
                controller.directions.value
                    ?.cameras
                    ?.isEmpty == true,
            )
            assertNull(routeCameraLine(controller.directions.value?.cameras))
        }

    @Test
    fun undoThroughEditClearsPreviousCamerasWhenRuleChangedOrCamerasOnRouteReturnsNull() =
        runTest {
            val baseRoute = Route(eastbound, seconds = 120.0, meters = 1_500.0)
            val sample = cameras("C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t\th")
            var followRules = false
            var cameraGate: CompletableDeferred<RouteCameras?>? = null
            val routing =
                object : Routing, WaypointRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(baseRoute, "https://v.test")

                    override suspend fun routeWaypoints(
                        waypoints: List<RouteWaypoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                    ): RouteAnswer = RouteAnswer.Found(baseRoute, "https://v.test")
                }
            val controller =
                DirectionsController(
                    routing = routing,
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { followRules },
                    camerasOnRoute = { r, rules ->
                        val activeGate = cameraGate
                        if (activeGate != null) activeGate.await() else routeCameras(r.points, sample, rules)
                    },
                )
            controller.start("osm:node/1", eastbound.last(), eastbound.first())
            advanceUntilIdle()
            assertEquals("1 speed camera on the way", routeCameraLine(controller.directions.value?.cameras))

            // Drag returns an equal Route; snapshot captures old unfiltered cameras.
            lateinit var outcome: RouteDragEditOutcome
            controller.addThroughPoint(GeoPoint(47.001, 8.01)) { outcome = it }
            advanceUntilIdle()
            val applied = assertIs<RouteDragEditOutcome.Applied>(outcome)

            // Switch the country rule on before Undo (so camerasFor == route && camerasForRule == true).
            followRules = true
            controller.onCameraRulesChanged(true)
            advanceUntilIdle()
            assertTrue(
                controller.directions.value
                    ?.cameras
                    ?.isEmpty == true,
            )

            // Undo must clear old snapshot cameras before re-checking (even when route == camerasFor) and stay null if camerasOnRoute gives null.
            val pendingCameras = CompletableDeferred<RouteCameras?>()
            cameraGate = pendingCameras
            controller.restoreThroughEdit(applied.snapshot)
            assertNull(controller.directions.value?.cameras)
            pendingCameras.complete(null)
            advanceUntilIdle()
            assertNull(controller.directions.value?.cameras)

            // And when camerasOnRoute returns filtered cameras, Undo must not keep the old snapshot's unfiltered cameras.
            cameraGate = null
            controller.restoreThroughEdit(applied.snapshot)
            advanceUntilIdle()
            assertTrue(
                controller.directions.value
                    ?.cameras
                    ?.isEmpty == true,
            )
            assertNull(routeCameraLine(controller.directions.value?.cameras))
        }

    @Test
    fun aRouteOverTheDateLineMatchesCamerasAndSectionsWithCumulativeMeters() {
        val all =
            cameras(
                "C\tn:1\t-16.50000\t179.99000\tspeed\t50\t\t\t\t",
                "C\tr:2\t-16.50000\t179.99500\taverage_speed\t80\tt:90\t-16.50000\t-179.99000\t",
            )
        val overTheLine = listOf(GeoPoint(-16.5, 179.98), GeoPoint(-16.5, -179.98))
        val found = routeCameras(overTheLine, all)
        assertEquals(2, found.cameras.size)
        val progressAtCam = routeProgress(Route(overTheLine, 60.0, 4_200.0), GeoPoint(-16.5, 179.99))
        assertEquals(progressAtCam.along, found.cameras[0].metersAlong, 1.0)
        val progressAtEnd = routeProgress(Route(overTheLine, 60.0, 4_200.0), GeoPoint(-16.5, -179.99))
        assertEquals(progressAtEnd.along, requireNotNull(found.cameras[1].endMetersAlong), 1.0)
    }

    @Test
    fun longRouteAt300KmAnd700KmUsesCumulativeMetersScaleAndWarnsBeforeCamera() {
        // Northbound ~778 km route (7.0 deg latitude, 1 deg steps).
        val pts = (0..7).map { i -> GeoPoint(47.0 + i, 8.0) }
        val totalMeters = cumulativeMeters(pts).last()
        val route =
            Route(
                points = pts,
                seconds = totalMeters / 14.0,
                meters = totalMeters,
                steps =
                    listOf(
                        RouteStep("Drive north.", Turn.Depart, totalMeters, pts.first(), 0, seconds = totalMeters / 14.0),
                        RouteStep("Arrive.", Turn.Arrive, 0.0, pts.last(), pts.lastIndex),
                    ),
            )
        // ~300 km (49.70 N) and ~700 km (53.30 N) cameras.
        val all =
            cameras(
                "C\tn:1\t49.70000\t8.00000\tspeed\t80\t\t\t\t",
                "C\tn:2\t53.30000\t8.00000\tspeed\t80\t\t\t\t",
            )
        val cams = routeCameras(route.points, all, borders = dummyBordersOutsideRoute)
        assertEquals(2, cams.cameras.size)

        val p300 = routeProgress(route, cams.cameras[0].point).along
        val p700 = routeProgress(route, cams.cameras[1].point).along
        assertEquals(p300, cams.cameras[0].metersAlong, 1.0)
        assertEquals(p700, cams.cameras[1].metersAlong, 1.0)

        // 200 m before the 700 km camera -> must warn with ~200 m ahead; 50 m past -> must clear.
        val before700 = pointAtAlong(route, p700 - 200.0)
        val progBefore = routeProgress(route, before700, previousAlong = p700 - 250.0)
        val warn = assertNotNull(activeCameraWarning(route, cams, progBefore.along, cameraWarningsEnabled = true))
        assertEquals(200.0, warn.metersAhead ?: -1.0, 2.0)

        val after700 = pointAtAlong(route, p700 + 50.0)
        val progAfter = routeProgress(route, after700, previousAlong = p700)
        assertNull(activeCameraWarning(route, cams, progAfter.along, cameraWarningsEnabled = true))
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
        assertEquals("1 speed camera on the way\u00A0· 1 danger zone", routeCameraLine(RouteCameras(at(CameraKind.Speed), 1)))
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
                    camerasOnRoute = { r, followRules ->
                        checks++
                        routeCameras(
                            r.points,
                            cameras("C\tn:1\t47.00000\t8.00500\tspeed\t\t\t\t\t"),
                            followRules,
                        )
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

    @Test
    fun parsesSpeedLimitsInKmhAndMphAndGermanyNoWarningsRule() {
        val parsed =
            cameras(
                "C\tn:1\t47.00000\t8.00500\tspeed\t50\t\t\t\tw",
                "C\tn:2\t47.00000\t8.01000\tred_light\t30 mph\t\t\t\t",
                "C\tr:3\t47.00000\t8.01200\taverage_speed\t80\tt:90\t47.00000\t8.01900\t",
            )
        assertEquals(CameraCountryRule.NoWarnings, parsed.ruleAt(0))
        assertEquals(50, parsed.maxSpeedAt(0))
        assertFalse(parsed.isMphAt(0))
        assertEquals(30, parsed.maxSpeedAt(1))
        assertTrue(parsed.isMphAt(1))
        assertEquals(80, parsed.maxSpeedAt(2))

        val withRules = routeCameras(eastbound, parsed, followCountryRules = true)
        assertEquals(3, withRules.cameras.size)
        assertFalse(withRules.cameras[0].warnable)
        assertTrue(withRules.cameras[1].warnable)
        assertTrue(withRules.cameras[2].warnable)
        assertNotNull(withRules.cameras[2].endMetersAlong)

        val withoutRules = routeCameras(eastbound, parsed, followCountryRules = false)
        assertTrue(withoutRules.cameras.all { it.warnable })
    }

    @Test
    fun activeCameraWarningRespectsLeadDistancePassedCameraAndSetting() {
        val longRoute =
            Route(
                points = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.03)),
                seconds = 180.0,
                meters = 2_280.0,
                steps =
                    listOf(
                        RouteStep("Drive east.", Turn.Depart, 2_280.0, GeoPoint(47.0, 8.0), 0, seconds = 180.0),
                        RouteStep("Arrive.", Turn.Arrive, 0.0, GeoPoint(47.0, 8.03), 1),
                    ),
            )
        val parsed =
            cameras(
                "C\tn:1\t47.00000\t8.01500\tspeed\t50\t\t\t\t",
            )
        val cams = routeCameras(longRoute.points, parsed, followCountryRules = true, borders = dummyBordersOutsideRoute)
        val camAlong = cams.cameras.single().metersAlong

        // Outside the 300 m lead -> null.
        assertNull(activeCameraWarning(longRoute, cams, camAlong - 350.0, cameraWarningsEnabled = true))

        // Inside the lead -> active with limit and distance.
        val active = assertNotNull(activeCameraWarning(longRoute, cams, camAlong - 200.0, cameraWarningsEnabled = true))
        assertEquals(CameraKind.Speed, active.kind)
        assertEquals(50, active.maxSpeed)
        assertEquals(200.0, active.metersAhead ?: -1.0, 1.0)
        assertFalse(active.inZone)

        // Motorway speed increases the warning lead up to 700 m.
        val motorwayTunnels = RouteTunnels(speedSpans = listOf(RouteSpeedSpan(0.0, 2_500.0, 36.0)))
        assertNotNull(activeCameraWarning(longRoute, cams, camAlong - 600.0, cameraWarningsEnabled = true, motorwayTunnels))

        // Passed camera goes quiet immediately.
        assertNull(activeCameraWarning(longRoute, cams, camAlong + 5.0, cameraWarningsEnabled = true))

        // Off switch silences warning.
        assertNull(activeCameraWarning(longRoute, cams, camAlong - 200.0, cameraWarningsEnabled = false))
    }

    @Test
    fun averageSpeedZoneWarnsFromStartToEndAndStopsAfterEnd() {
        val longRoute = Route(listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.04)), seconds = 180.0, meters = 3_000.0)
        val parsed = cameras("C\tr:1\t47.00000\t8.01000\taverage_speed\t80\tt:90\t47.00000\t8.03000\t")
        val cams = routeCameras(longRoute.points, parsed, followCountryRules = true, borders = dummyBordersOutsideRoute)
        val cam = cams.cameras.single()
        val endAlong = requireNotNull(cam.endMetersAlong)

        val approaching = assertNotNull(activeCameraWarning(longRoute, cams, cam.metersAlong - 150.0, true))
        assertFalse(approaching.inZone)
        assertEquals(CameraKind.AverageSpeed, approaching.kind)
        assertEquals(80, approaching.maxSpeed)

        val inside = assertNotNull(activeCameraWarning(longRoute, cams, (cam.metersAlong + endAlong) / 2.0, true))
        assertTrue(inside.inZone)
        assertEquals(approaching.key, inside.key)
        assertEquals((endAlong - cam.metersAlong) / 2.0, inside.metersAhead ?: -1.0, 1.0)
        assertTrue("left" in cameraWarningText(inside))

        assertNull(activeCameraWarning(longRoute, cams, endAlong + 10.0, true))
    }

    @Test
    fun countryBorderOnRouteAppliesSwitzerlandGermanyAndFranceRules() {
        // West -> east crossing four country rules along one route: CH (h), DE (w), FR (z), AT (show).
        val borderRoute = Route(listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.10)), seconds = 300.0, meters = 7_600.0)
        val parsed =
            cameras(
                "C\tn:1\t47.00000\t8.01000\tspeed\t50\t\t\t\th",
                "C\tn:2\t47.00000\t8.03000\tspeed\t70\t\t\t\tw",
                "C\tn:3\t47.00000\t8.06000\tspeed\t90\t\t\t\tz",
                "C\tn:4\t47.00000\t8.09000\tred_light\t60\t\t\t\t",
            )
        val ruled = routeCameras(borderRoute.points, parsed, followCountryRules = true, borders = dummyBordersOutsideRoute)
        assertEquals(2, ruled.cameras.size) // DE + AT
        assertEquals(1, ruled.dangerZones) // FR
        assertEquals(1, ruled.dangerZoneRanges.size)

        // Switzerland hidden -> no warning.
        assertNull(activeCameraWarning(borderRoute, ruled, 700.0, true))
        // Germany no-warnings -> counted on route, no guidance warning.
        assertNull(activeCameraWarning(borderRoute, ruled, ruled.cameras[0].metersAlong - 150.0, true))
        // France danger zone -> warns without exact kind or speed limit.
        val frZone = ruled.dangerZoneRanges.single()
        val frWarning = assertNotNull(activeCameraWarning(borderRoute, ruled, frZone.startMeters + 100.0, true))
        assertNull(frWarning.kind)
        assertNull(frWarning.maxSpeed)
        assertTrue(frWarning.inZone)
        assertEquals("Danger zone", cameraWarningText(frWarning))
        // Austria shown -> exact warning with limit.
        val atCam = ruled.cameras[1]
        val atWarning = assertNotNull(activeCameraWarning(borderRoute, ruled, atCam.metersAlong - 150.0, true))
        assertEquals(CameraKind.RedLight, atWarning.kind)
        assertEquals(60, atWarning.maxSpeed)

        // Country rules off -> all 4 warn with exact spots.
        val unruled = routeCameras(borderRoute.points, parsed, followCountryRules = false)
        assertEquals(4, unruled.cameras.size)
        assertEquals(0, unruled.dangerZones)
        assertTrue(unruled.cameras.all { it.warnable })
        assertNotNull(activeCameraWarning(borderRoute, unruled, unruled.cameras[0].metersAlong - 150.0, true))
        assertNotNull(activeCameraWarning(borderRoute, unruled, unruled.cameras[1].metersAlong - 150.0, true))
    }

    @Test
    fun guidanceKeepsCamerasUpdatesWarningInTunnelAndClearsOnPassOrDisable() =
        runTest {
            val route =
                Route(
                    points = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.02), GeoPoint(47.0, 8.04)),
                    seconds = 200.0,
                    meters = 3_040.0,
                    steps =
                        listOf(
                            RouteStep("Drive east.", Turn.Depart, 3_040.0, GeoPoint(47.0, 8.0), 0, seconds = 200.0),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, GeoPoint(47.0, 8.04), 2),
                        ),
                )
            val all =
                cameras(
                    // At ~1520 m along (8.02), plus a parallel-street camera 111 m north and an opposite-way camera.
                    "C\tn:1\t47.00000\t8.02000\tspeed\t80\t\t\t\t",
                    "C\tn:2\t47.00100\t8.01500\tspeed\t50\t\t\t\t",
                    "C\tr:3\t47.00000\t8.01800\tspeed\t50\tt:270\t\t\t",
                )
            var warningsOn = true
            var followRules = true
            val fakeTime = kotlin.time.TestTimeSource()
            val routing =
                object : Routing, TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = """{"edges":[{"tunnel":true,"length":3.04,"speed":80,"end_shape_index":2}]}"""
                }
            val controller =
                DirectionsController(
                    routing = routing,
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    timeSource = fakeTime,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { followRules },
                    cameraWarnings = { warningsOn },
                    camerasOnRoute = { r, rules ->
                        routeCameras(r.points, all, rules, if (rules) dummyBordersOutsideRoute else null)
                    },
                )
            controller.start("osm:node/1", route.points.last(), route.points.first())
            advanceUntilIdle()
            assertEquals(
                1,
                controller.directions.value
                    ?.cameras
                    ?.cameras
                    ?.size,
            )

            controller.startGuidance(route.points.first())
            advanceUntilIdle()
            assertNotNull(controller.directions.value?.cameras)
            assertNull(controller.directions.value?.cameraWarning)

            // Drive at ~15 m/s up to ~1,300 m (220 m before camera inside tunnel).
            controller.guide(GeoPoint(47.0, 8.014), age = 0.seconds)
            fakeTime += 2.seconds
            controller.guide(GeoPoint(47.0, 8.016), age = 0.seconds)
            val preWarn = assertNotNull(controller.directions.value?.cameraWarning)
            assertEquals(80, preWarn.maxSpeed)

            // Disable Camera warnings switch -> clears immediately; re-enable -> restores.
            warningsOn = false
            controller.onCameraWarningsChanged(false)
            assertNull(controller.directions.value?.cameraWarning)
            warningsOn = true
            controller.onCameraWarningsChanged(true)
            assertNotNull(controller.directions.value?.cameraWarning)

            // GPS drops inside tunnel -> tickGuidance advances past camera -> goes quiet.
            fakeTime += 20.seconds
            controller.tickGuidance()
            assertTrue(controller.directions.value?.tunnelEstimated == true)
            assertNull(controller.directions.value?.cameraWarning)

            controller.endGuidance()
            assertNull(controller.directions.value?.cameraWarning)
        }

    @Test
    fun borderRoutesUseCarsOwnCountryAcrossAustriaSwitzerlandFranceGermanyAndBelgium() =
        runTest {
            registerTestSearchAssets()
            val borders = requireNotNull(CameraBordersStore.load(Dispatchers.Unconfined))

            // 1. Austria -> Switzerland (Hohenems AT -> Diepoldsau CH -> Widnau CH -> Lustenau AT),
            //    plus Switzerland -> Austria with an Austrian camera ~600 m inside AT (within 700 m motorway lead).
            //    At lat 47.41, CH border is near lon 9.6505.
            val chToAtPoints =
                listOf(
                    GeoPoint(47.41000, 9.63500), // Switzerland (Diepoldsau)
                    GeoPoint(47.41000, 9.67000), // Austria (Hohenems/Lustenau side)
                )
            val chToAtRoute =
                Route(
                    points = chToAtPoints,
                    seconds = 100.0,
                    meters = cumulativeMeters(chToAtPoints).last(),
                )
            // Camera at 9.65850 (~600 m inside AT from the CH border at ~9.6505, within 700 m motorway lead).
            val atCams =
                cameras(
                    "C\tn:1\t47.41000\t9.65850\tspeed\t100\t\t\t\t",
                )
            val chToAtRuled = routeCameras(chToAtRoute.points, atCams, followCountryRules = true, borders = borders)
            val chCamAlong = chToAtRuled.cameras.single().metersAlong
            val motorway = RouteTunnels(speedSpans = listOf(RouteSpeedSpan(0.0, chToAtRoute.meters, 36.0)))
            for ((lat, lon, expectWarn) in listOf(
                Triple(47.41000, 9.64000, false), // Inside CH
                Triple(47.41000, 9.65000, false), // Inside CH right near border (cam ~640 m ahead < 700 m lead)
                Triple(47.41000, 9.65500, true), // Well inside AT (> 250 m past border) and ~260 m before camera
                Triple(47.41000, 9.66000, false), // Past camera
            )) {
                val along = routeProgress(chToAtRoute, GeoPoint(lat, lon), previousAlong = 0.0).along
                val warn = activeCameraWarning(chToAtRoute, chToAtRuled, along, true, motorway)
                if (expectWarn) {
                    assertNotNull(warn, "Expected AT warning at ($lat, $lon), along=$along cam=$chCamAlong")
                } else {
                    assertNull(warn, "Expected quiet at ($lat, $lon), along=$along cam=$chCamAlong")
                }
            }

            // Austria -> Switzerland: AT camera near AT side warns in AT, silent once in CH.
            val atToChPoints = chToAtPoints.reversed()
            val atToChRoute = Route(atToChPoints, 100.0, cumulativeMeters(atToChPoints).last())
            val atToChRuled = routeCameras(atToChRoute.points, atCams, followCountryRules = true, borders = borders)
            val inAtWarn =
                activeCameraWarning(
                    atToChRoute,
                    atToChRuled,
                    routeProgress(atToChRoute, GeoPoint(47.41000, 9.66200)).along,
                    true,
                    motorway,
                )
            assertNotNull(inAtWarn)
            assertNull(
                activeCameraWarning(
                    atToChRoute,
                    atToChRuled,
                    routeProgress(atToChRoute, GeoPoint(47.41000, 9.64300), previousAlong = 1_500.0).along,
                    true,
                    motorway,
                ),
            )

            // 2. France <-> Germany (Strasbourg FR <-> Kehl DE): French danger zone must never warn in DE,
            //    and a German/neighboring camera never warns in DE.
            val frToDePoints =
                listOf(
                    GeoPoint(48.57200, 7.77000), // Strasbourg FR
                    GeoPoint(48.57200, 7.83500), // Kehl DE
                )
            val frToDeRoute = Route(frToDePoints, 200.0, cumulativeMeters(frToDePoints).last())
            val frCam = cameras("C\tn:1\t48.57200\t7.79300\tspeed\t50\t\t\t\tz")
            val frToDeRuled = routeCameras(frToDeRoute.points, frCam, followCountryRules = true, borders = borders)
            assertEquals(1, frToDeRuled.dangerZones)
            // DangerZoneRange extends 4 km past start (~7.793 + 4 km = well past Kehl 7.835),
            // yet driving in DE stays completely silent while driving in FR warns Danger zone.
            for ((lon, expectZone) in listOf(
                7.78500 to true, // Strasbourg FR
                7.79600 to true, // Just before Rhine bridge on FR side
                7.81200 to false, // Kehl DE (inside 4 km range, must be silent!)
                7.82500 to false, // Further inside Kehl DE (must be silent!)
            )) {
                val along = routeProgress(frToDeRoute, GeoPoint(48.57200, lon)).along
                val warn = activeCameraWarning(frToDeRoute, frToDeRuled, along, true)
                if (expectZone) {
                    assertNotNull(warn, "Expected FR danger zone at lon=$lon")
                    assertNull(warn.kind)
                } else {
                    assertNull(warn, "Expected DE silent at lon=$lon")
                }
            }

            // Germany -> France: driving in DE within the 500-2000 m deterministic lead before the FR camera stays silent,
            // then warns Danger zone once across the border in FR.
            val deToFrPoints = frToDePoints.reversed()
            val deToFrRoute = Route(deToFrPoints, 200.0, cumulativeMeters(deToFrPoints).last())
            val deToFrRuled = routeCameras(deToFrRoute.points, frCam, followCountryRules = true, borders = borders)
            assertNull(
                activeCameraWarning(
                    deToFrRoute,
                    deToFrRuled,
                    routeProgress(deToFrRoute, GeoPoint(48.57200, 7.81200)).along,
                    true,
                ),
            )
            val onceInFr =
                activeCameraWarning(
                    deToFrRoute,
                    deToFrRuled,
                    routeProgress(deToFrRoute, GeoPoint(48.57200, 7.78800), previousAlong = 2_000.0).along,
                    true,
                )
            assertNotNull(onceInFr)
            assertNull(onceInFr.kind)

            // 3. France -> Belgium (Halluin FR -> Menen BE, border near lat 50.772 at lon 3.160):
            //    while in FR approaching a Belgian exact camera across the border, never reveal the exact spot in FR;
            //    warn once across the border in BE.
            val frToBePoints =
                listOf(
                    GeoPoint(50.75000, 3.16000), // Halluin FR
                    GeoPoint(50.79000, 3.16000), // Menen BE
                )
            val frToBeRoute = Route(frToBePoints, 200.0, cumulativeMeters(frToBePoints).last())
            val beCamOnly = cameras("C\tn:2\t50.78250\t3.16000\tspeed\t70\t\t\t\t")
            val frToBeOnlyBeRuled = routeCameras(frToBeRoute.points, beCamOnly, followCountryRules = true, borders = borders)
            // Inside FR / quiet border zone (50.7765): BE camera is ~667 m ahead (< 700 m lead), must stay hidden.
            assertNull(
                activeCameraWarning(
                    frToBeRoute,
                    frToBeOnlyBeRuled,
                    routeProgress(frToBeRoute, GeoPoint(50.77650, 3.16000), previousAlong = 2_800.0).along,
                    true,
                    motorway,
                ),
            )
            // Inside BE past border pad (50.7805, > 330 m from FR): exact BE camera warns with 70 km/h limit.
            val inBe =
                activeCameraWarning(
                    frToBeRoute,
                    frToBeOnlyBeRuled,
                    routeProgress(frToBeRoute, GeoPoint(50.78050, 3.16000), previousAlong = 3_200.0).along,
                    true,
                    motorway,
                )
            assertEquals(CameraKind.Speed, inBe?.kind)
            assertEquals(70, inBe?.maxSpeed)

            // Also with an FR danger-zone camera earlier on the route, FR shows only Danger zone and never BE exact spot.
            val beAndFrCams =
                cameras(
                    "C\tn:1\t50.75600\t3.16000\tspeed\t50\t\t\t\tz", // FR camera -> danger zone
                    "C\tn:2\t50.78250\t3.16000\tspeed\t70\t\t\t\t", // BE camera across border
                )
            val frToBeRuled = routeCameras(frToBeRoute.points, beAndFrCams, followCountryRules = true, borders = borders)
            val inFrWithZone =
                assertNotNull(
                    activeCameraWarning(
                        frToBeRoute,
                        frToBeRuled,
                        routeProgress(frToBeRoute, GeoPoint(50.77400, 3.16000), previousAlong = 2_500.0).along,
                        true,
                        motorway,
                    ),
                )
            assertNull(inFrWithZone.kind)
            assertTrue(inFrWithZone.inZone)

            // Switching Camera rules by country OFF behaves as before (no border stretches, all warnable).
            val rulesOff = routeCameras(chToAtRoute.points, atCams, followCountryRules = false, borders = borders)
            assertTrue(rulesOff.noWarningStretches.isEmpty())
            assertTrue(rulesOff.dangerZoneOnlyStretches.isEmpty())
        }

    @Test
    fun crossBorderFrenchGermanSectionCountsAsDangerZoneWithoutExactSpotOrLiveWarning() {
        val cross =
            cameras(
                "C\tr:1\t48.57200\t7.79500\taverage_speed\t80\tt:90\t48.57200\t7.81500\tx",
            )
        val crossPoints = listOf(GeoPoint(48.57200, 7.78500), GeoPoint(48.57200, 7.82500))
        val crossRoute = Route(crossPoints, 180.0, cumulativeMeters(crossPoints).last())

        val ruled = routeCameras(crossRoute.points, cross, followCountryRules = true)
        assertEquals(emptyList(), ruled.cameras)
        assertEquals(1, ruled.dangerZones)
        assertEquals(emptyList(), ruled.dangerZoneRanges)
        assertEquals("1 danger zone on the way", routeCameraLine(ruled))
        assertNull(activeCameraWarning(crossRoute, ruled, 500.0, cameraWarningsEnabled = true))

        val unruled = routeCameras(crossRoute.points, cross, followCountryRules = false)
        assertEquals(1, unruled.cameras.size)
        assertTrue(unruled.cameras.single().warnable)
    }

    @Test
    fun missingCorruptOrIncompleteBorderFileDisablesLiveWarningsWhileKeepingPlannedCounts() =
        runTest {
            registerTestSearchAssets()
            val realBordersText = requireNotNull(readBundledAssetText("routing/camera-borders.tsv.gz"))
            val textWithoutDe = stripCountryFromBorders(realBordersText, "DE")
            val realGzBytes = loadBundledBytes("routing/camera-borders.tsv.gz")
            val brokenGzBytes = realGzBytes.copyOf(realGzBytes.size / 2)

            // Route from Strasbourg FR -> Kehl DE (z danger zone extending into Kehl DE + DE w camera) -> Bregenz AT (unruled):
            // planned counts must keep 2 exact cameras and 1 danger zone; live warnings must stay silent everywhere without usable borders.
            val routePoints =
                listOf(
                    GeoPoint(48.57200, 7.78500), // Strasbourg FR
                    GeoPoint(48.57200, 7.83500), // Kehl DE
                    GeoPoint(47.51000, 9.72000),
                    GeoPoint(47.51000, 9.74000), // Bregenz AT
                )
            val route = Route(routePoints, seconds = 7_200.0, meters = cumulativeMeters(routePoints).last())
            val camerasText =
                "#\t2026-12-31\t3\n" +
                    "C\tn:1\t48.57200\t7.79300\tspeed\t50\t\t\t\tz\n" +
                    "C\tn:2\t48.57200\t7.82500\tspeed\t50\t\t\t\tw\n" +
                    "C\tn:3\t47.51000\t9.73000\tspeed\t80\t\t\t\t\n"
            val all = parseFixedCameras(camerasText)

            suspend fun checkControllerWithoutUsableBorders(borderBytes: ByteArray?) {
                FixedCameraStore.clearForTest()
                CameraBordersStore.clearForTest()
                registerBundledAssets { path ->
                    when (path) {
                        "routing/cameras.tsv.gz" -> camerasText.encodeToByteArray()
                        "routing/camera-borders.tsv.gz" -> borderBytes
                        else -> null
                    }
                }
                assertNull(CameraBordersStore.load(Dispatchers.Unconfined))
                assertFalse(CameraBordersStore.isLoaded)

                val routing =
                    object : Routing {
                        override suspend fun route(
                            points: List<GeoPoint>,
                            mode: TravelMode,
                        ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")
                    }
                val controller =
                    DirectionsController(
                        routing = routing,
                        scope = this,
                        work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                        emissionZonesProvider = { emptyList() },
                        cameraRulesByCountry = { true },
                        cameraWarnings = { true },
                    )
                controller.start("osm:node/2", routePoints.last(), routePoints.first())
                repeat(200) {
                    advanceUntilIdle()
                    if (controller.directions.value?.cameras != null) return@repeat
                    kotlinx.coroutines.withContext(Dispatchers.Default) { kotlinx.coroutines.delay(10) }
                }
                val planned = requireNotNull(controller.directions.value?.cameras)
                assertEquals(2, planned.cameras.size)
                assertEquals(1, planned.dangerZones)
                assertEquals("2 speed cameras on the way\u00A0· 1 danger zone", routeCameraLine(planned))

                // No live warning in France, Germany (even inside the 4 km FR danger-zone span), or on the rest of the route (Austria).
                val frZone = planned.dangerZoneRanges.single()
                val deCam = planned.cameras[0]
                val atCam = planned.cameras[1]
                assertNull(activeCameraWarning(route, planned, frZone.startMeters + 100.0, cameraWarningsEnabled = true))
                assertNull(activeCameraWarning(route, planned, deCam.metersAlong - 150.0, cameraWarningsEnabled = true))
                assertNull(activeCameraWarning(route, planned, atCam.metersAlong - 150.0, cameraWarningsEnabled = true))

                // Also when starting guidance, DirectionsController never emits a live cameraWarning.
                controller.startGuidance(routePoints.first())
                advanceUntilIdle()
                controller.guide(GeoPoint(48.57200, 7.79000), age = 0.seconds) // FR danger zone
                assertNull(controller.directions.value?.cameraWarning)
                controller.guide(GeoPoint(48.57200, 7.82350), age = 0.seconds) // Kehl DE inside FR 4 km span
                assertNull(controller.directions.value?.cameraWarning)
                controller.guide(GeoPoint(47.51000, 9.72800), age = 0.seconds) // ~150 m before AT camera
                assertNull(controller.directions.value?.cameraWarning)

                // With Camera rules by country OFF, live warnings still work even without borders.
                val rulesOff = routeCameras(route.points, all, followCountryRules = false, borders = null)
                assertEquals(3, rulesOff.cameras.size)
                assertNotNull(activeCameraWarning(route, rulesOff, rulesOff.cameras[2].metersAlong - 150.0, true))
            }

            try {
                // Any missing country or truncated polygon file fails validation.
                assertNull(parseCameraBorders(stripCountryFromBorders(realBordersText, "CH")))
                assertNull(parseCameraBorders(stripCountryFromBorders(realBordersText, "LI")))
                assertNull(parseCameraBorders(stripCountryFromBorders(realBordersText, "DE")))
                assertNull(parseCameraBorders(stripCountryFromBorders(realBordersText, "FR")))
                assertNull(parseCameraBorders(realBordersText.substring(0, realBordersText.length / 2)))

                // 1. Missing border file.
                checkControllerWithoutUsableBorders(null)
                // 2. Broken / truncated gzip border file.
                checkControllerWithoutUsableBorders(brokenGzBytes)
                // 3. Border file missing DE: rejected and not cached.
                checkControllerWithoutUsableBorders(textWithoutDe.encodeToByteArray())
                // Confirm a valid file afterwards can still load once the incomplete one wasn't kept.
                registerBundledAssets { path ->
                    if (path == "routing/camera-borders.tsv.gz") realBordersText.encodeToByteArray() else null
                }
                assertNotNull(CameraBordersStore.load(Dispatchers.Unconfined))
                assertTrue(CameraBordersStore.isLoaded)
            } finally {
                FixedCameraStore.clearForTest()
                CameraBordersStore.clearForTest()
                registerTestSearchAssets()
            }
        }

    @Test
    fun borderRulesHandleBusingenCampioneAndRoutesStartingInsideRestrictedCountries() =
        runTest {
            registerTestSearchAssets()
            val borders = requireNotNull(CameraBordersStore.load(Dispatchers.Unconfined))

            // 1. Büsingen (German exclave inside Switzerland, ~47.697, 8.690):
            //    DE rules suppress live warnings while inside Büsingen; nearby CH also suppresses.
            val busingenPoints =
                listOf(
                    GeoPoint(47.69700, 8.68000), // Inside Büsingen (DE)
                    GeoPoint(47.69700, 8.70500), // Still inside Büsingen (DE)
                )
            val busingenRoute = Route(busingenPoints, 120.0, cumulativeMeters(busingenPoints).last())
            val busingenCam = cameras("C\tn:1\t47.69700\t8.69800\tspeed\t50\t\t\t\t")
            val busingenRuled = routeCameras(busingenRoute.points, busingenCam, followCountryRules = true, borders = borders)
            val busingenCamAlong = busingenRuled.cameras.single().metersAlong
            assertTrue(busingenRuled.isInNoWarningStretch(busingenCamAlong - 150.0))
            assertNull(activeCameraWarning(busingenRoute, busingenRuled, busingenCamAlong - 150.0, cameraWarningsEnabled = true))
            val busingenUnruled = routeCameras(busingenRoute.points, busingenCam, followCountryRules = false, borders = borders)
            assertNotNull(activeCameraWarning(busingenRoute, busingenUnruled, busingenCamAlong - 150.0, cameraWarningsEnabled = true))

            // 2. Campione d'Italia (Italian exclave inside Switzerland, ~45.972, 8.970):
            //    CH hole lets an Italian camera warn well inside the enclave (> 250 m from CH border),
            //    while staying quiet once back inside Switzerland.
            val campionePoints =
                listOf(
                    GeoPoint(45.97250, 8.96750), // Interior of Campione d'Italia (IT)
                    GeoPoint(45.97250, 8.98500), // Crosses east into Switzerland (CH)
                )
            val campioneRoute = Route(campionePoints, 120.0, cumulativeMeters(campionePoints).last())
            val campioneCam = cameras("C\tn:1\t45.97250\t8.97250\tspeed\t50\t\t\t\t")
            val campioneRuled = routeCameras(campioneRoute.points, campioneCam, followCountryRules = true, borders = borders)
            val inCampioneAlong = routeProgress(campioneRoute, GeoPoint(45.97250, 8.96900)).along
            val inCampioneWarn = assertNotNull(activeCameraWarning(campioneRoute, campioneRuled, inCampioneAlong, true))
            assertEquals(CameraKind.Speed, inCampioneWarn.kind)
            assertEquals(50, inCampioneWarn.maxSpeed)
            // Once past the enclave in CH, a camera in CH is quiet.
            val chCam = cameras("C\tn:2\t45.97250\t8.98400\tspeed\t50\t\t\t\t")
            val campioneToCh = routeCameras(campioneRoute.points, chCam, followCountryRules = true, borders = borders)
            val inChAlong = routeProgress(campioneRoute, GeoPoint(45.97250, 8.98100), previousAlong = 800.0).along
            assertNull(activeCameraWarning(campioneRoute, campioneToCh, inChAlong, true))

            // 3. Routes starting directly inside CH, DE, and FR start their stretch at 0.0.
            val chStartPts = listOf(GeoPoint(47.37690, 8.54170), GeoPoint(47.38690, 8.54170))
            val startInCh =
                routeCameras(
                    chStartPts, // Zurich
                    cameras("C\tn:1\t47.38100\t8.54170\tspeed\t50\t\t\t\t"),
                    followCountryRules = true,
                    borders = borders,
                )
            assertTrue(startInCh.isInNoWarningStretch(0.0))
            assertNull(activeCameraWarning(Route(chStartPts, 60.0, cumulativeMeters(chStartPts).last()), startInCh, 300.0, true))

            val deStartPts = listOf(GeoPoint(48.57200, 7.82500), GeoPoint(48.57200, 7.84500))
            val startInDe =
                routeCameras(
                    deStartPts, // Kehl DE
                    cameras("C\tn:1\t48.57200\t7.83500\tspeed\t50\t\t\t\t"),
                    followCountryRules = true,
                    borders = borders,
                )
            assertTrue(startInDe.isInNoWarningStretch(0.0))
            assertNull(activeCameraWarning(Route(deStartPts, 100.0, cumulativeMeters(deStartPts).last()), startInDe, 550.0, true))

            val frStartPts = listOf(GeoPoint(48.57200, 7.77000), GeoPoint(48.57200, 7.79000))
            val frStartRoute = Route(frStartPts, 100.0, cumulativeMeters(frStartPts).last())
            val startInFr =
                routeCameras(
                    frStartPts, // Strasbourg FR
                    cameras("C\tn:1\t48.57200\t7.78000\tspeed\t50\t\t\t\t"),
                    followCountryRules = true,
                    borders = borders,
                )
            assertTrue(startInFr.isInDangerZoneOnlyStretch(0.0))
            assertNull(activeCameraWarning(frStartRoute, startInFr, 550.0, true))
        }

    private fun stripCountryFromBorders(
        text: String,
        isoToDrop: String,
    ): String {
        val out = StringBuilder()
        var skipping = false
        for (line in text.lineSequence()) {
            if (line.isEmpty()) continue
            if (line.startsWith("B\t")) {
                val iso =
                    line
                        .substring(2)
                        .substringBefore('\t')
                        .trim()
                        .uppercase()
                skipping = iso == isoToDrop
            }
            if (!skipping) out.append(line).append('\n')
        }
        return out.toString()
    }

    private fun loadBundledBytes(path: String): ByteArray {
        var captured: ByteArray? = null
        // Read via readBundledAssetText fallback won't return raw gz; read from the fixture opener directly.
        val candidates =
            listOf(
                "../androidApp/src/main/assets/$path",
                "androidApp/src/main/assets/$path",
                "src/main/assets/$path",
            )
        for (c in candidates) {
            val p = okio.Path.run { c.toPath() }
            if (okio.FileSystem.SYSTEM.exists(p)) {
                captured = okio.FileSystem.SYSTEM.read(p) { readByteArray() }
                break
            }
        }
        return requireNotNull(captured) { "Missing test asset $path" }
    }

    private fun abs(x: Double) = kotlin.math.abs(x)

    private fun straightCarRoute(points: List<GeoPoint>): Route {
        val cum = cumulativeMeters(points)
        val total = cum.last()
        val seconds = total / 15.0
        val steps =
            listOf(
                RouteStep("Drive.", Turn.Depart, total, points.first(), shapeIndex = 0, seconds = seconds),
                RouteStep("Arrive.", Turn.Arrive, 0.0, points.last(), shapeIndex = points.lastIndex, seconds = 0.0),
            )
        return Route(
            points = points,
            seconds = seconds,
            meters = total,
            steps = steps,
            legs = listOf(RouteLeg(seconds = seconds, meters = total, stepRange = steps.indices, endPointIndex = points.lastIndex)),
        )
    }

    @Test
    fun savedCarRouteCameraWarningUpdatesAlongRouteClearsAfterPassOffRouteArrivalAndRejoin() =
        runTest {
            val points =
                listOf(
                    GeoPoint(47.0, 8.000),
                    GeoPoint(47.0, 8.020),
                    GeoPoint(47.0, 8.040),
                )
            val route = straightCarRoute(points)
            val all =
                cameras(
                    // cam1 ~1140 m (8.015), cam2 ~2280 m (8.030), cam3 ~3032 m (8.0399, within 10 m of end).
                    "C\tn:1\t47.00000\t8.01500\tspeed\t50\t\t\t\t",
                    "C\tn:2\t47.00000\t8.03000\tred_light\t60\t\t\t\t",
                    "C\tn:3\t47.00000\t8.03990\tspeed\t50\t\t\t\t",
                )
            var approachGate = CompletableDeferred<Unit>()
            var failApproach = false
            val routing =
                object : Routing, TraceRouteRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        approachGate.await()
                        if (failApproach) return RouteAnswer.Unreachable
                        val approachRoute = straightCarRoute(listOf(points.first(), points.last()))
                        return RouteAnswer.Found(approachRoute, "https://v.test")
                    }

                    override suspend fun traceRoute(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                        vehicle: VehicleProfile,
                        stopIndices: Set<Int>,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")
                }
            val fakeTime = kotlin.time.TestTimeSource()
            val controller =
                DirectionsController(
                    routing = routing,
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    timeSource = fakeTime,
                    bootTime = fakeTime,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { true },
                    cameraWarnings = { true },
                    camerasOnRoute = { r, rules ->
                        routeCameras(r.points, all, rules, if (rules) dummyBordersOutsideRoute else null)
                    },
                )
            val track = OpenTrack(Track("Saved drive", listOf(points)), "Saved drive", openedAt = 1L, mode = TravelMode.Car)
            controller.startSavedRoute(track, TravelMode.Car, points.first())
            advanceUntilIdle()

            val initial = assertNotNull(controller.directions.value)
            assertEquals(3, initial.cameras?.cameras?.size)
            assertNull(initial.cameraWarning, "far ahead of first camera must not warn")

            // 1. Approaching first camera: distance decreases across fixes.
            fakeTime += 120.seconds
            controller.guide(GeoPoint(47.0, 8.0120), age = 0.seconds)
            val firstWarn = assertNotNull(controller.directions.value?.cameraWarning)
            assertEquals(CameraKind.Speed, firstWarn.kind)
            assertEquals(50, firstWarn.maxSpeed)

            fakeTime += 20.seconds
            controller.guide(GeoPoint(47.0, 8.0138), age = 0.seconds)
            val closerWarn = assertNotNull(controller.directions.value?.cameraWarning)
            assertEquals(firstWarn.key, closerWarn.key)
            assertTrue(
                (closerWarn.metersAhead ?: Double.MAX_VALUE) < (firstWarn.metersAhead ?: 0.0) - 100.0,
                "Expected distance to decrease: ${firstWarn.metersAhead} -> ${closerWarn.metersAhead}",
            )

            // 2. Passed first camera: warning clears immediately.
            fakeTime += 20.seconds
            controller.guide(GeoPoint(47.0, 8.0155), age = 0.seconds)
            assertNull(controller.directions.value?.cameraWarning, "passed camera must stop warning")

            // 3. Approaching second camera: warns with the second camera.
            fakeTime += 120.seconds
            controller.guide(GeoPoint(47.0, 8.0280), age = 0.seconds)
            val secondWarn = assertNotNull(controller.directions.value?.cameraWarning)
            assertEquals(CameraKind.RedLight, secondWarn.kind)
            assertTrue(secondWarn.key != firstWarn.key)

            // 4. Going off the route clears the warning.
            fakeTime += 10.seconds
            controller.guide(GeoPoint(47.0020, 8.0280), age = 0.seconds)
            fakeTime += 5.seconds
            controller.guide(GeoPoint(47.0022, 8.0280), age = 0.seconds)
            assertTrue(
                controller.directions.value
                    ?.progress
                    ?.offRoute == true,
            )
            assertNull(controller.directions.value?.cameraWarning, "off-route must clear camera warning")

            // 5. Joining again (Continue from here) while approaching a camera clears the old warning immediately.
            failApproach = true
            approachGate = CompletableDeferred()
            // First get back on the line near cam2 so a warning is active, then tap Continue from here from > 50 m away.
            fakeTime += 5.seconds
            controller.guide(GeoPoint(47.0, 8.0282), age = 0.seconds)
            assertNotNull(controller.directions.value?.cameraWarning)
            controller.routeAgainFrom(GeoPoint(47.0025, 8.0282))
            runCurrent()
            assertTrue(controller.directions.value?.rerouting == true)
            assertNull(controller.directions.value?.cameraWarning, "Continue from here must not keep warning from the old line")
            approachGate.complete(Unit)
            advanceUntilIdle()
            assertNull(controller.directions.value?.cameraWarning, "failed Continue from here must leave warning null")

            // Successful Continue from here clears old warning while joining, then warns on the joined route and clears on arrival.
            failApproach = false
            approachGate = CompletableDeferred()
            fakeTime += 5.seconds
            controller.guide(GeoPoint(47.0, 8.0284), age = 0.seconds)
            assertNotNull(controller.directions.value?.cameraWarning)
            controller.routeAgainFrom(GeoPoint(47.0010, 8.0284))
            runCurrent()
            assertTrue(controller.directions.value?.rerouting == true)
            assertNull(controller.directions.value?.cameraWarning)
            approachGate.complete(Unit)
            advanceUntilIdle()
            assertFalse(controller.directions.value?.rerouting == true)
            assertNotNull(controller.directions.value?.cameras)

            // Back on line approaching cam3 near the end: warns while > 25 m from end, then clears once arrived (< 25 m).
            fakeTime += 120.seconds
            controller.guide(GeoPoint(47.0, 8.0378), age = 0.seconds)
            val thirdWarn = assertNotNull(controller.directions.value?.cameraWarning)
            assertEquals(CameraKind.Speed, thirdWarn.kind)

            fakeTime += 20.seconds
            controller.guide(GeoPoint(47.0, 8.0398), age = 0.seconds)
            val arrivedDir = assertNotNull(controller.directions.value)
            assertTrue(arrivedDir.progress?.arrived == true)
            assertNull(arrivedDir.cameraWarning, "arrived must clear camera warning even with camera right ahead")
        }

    @Test
    fun savedCarRouteFromAustriaAndFranceIntoSwitzerlandAndGermanyHasNoWarningsThere() =
        runTest {
            registerTestSearchAssets()
            val borders = requireNotNull(CameraBordersStore.load(Dispatchers.Unconfined))

            // A. Austria (Bregenz) -> Switzerland (St. Margrethen) -> Germany (Lindau)
            val atChDePoints =
                listOf(
                    GeoPoint(47.51500, 9.74000), // Bregenz AT
                    GeoPoint(47.50500, 9.72600), // AT camera spot
                    GeoPoint(47.45400, 9.63700), // St. Margrethen CH
                    GeoPoint(47.55000, 9.69000), // Lindau DE
                )
            val atChDeRoute = straightCarRoute(atChDePoints)
            val atChDeCams =
                cameras(
                    "C\tn:1\t47.50500\t9.72600\tspeed\t60\t\t\t\t", // AT
                    "C\tn:2\t47.45400\t9.63700\tspeed\t50\t\t\t\th", // CH
                    "C\tn:3\t47.54700\t9.68800\tspeed\t50\t\t\t\tw", // DE
                )
            val atFakeTime = kotlin.time.TestTimeSource()
            val atController =
                DirectionsController(
                    routing =
                        object : Routing, TraceRouteRouting {
                            override suspend fun route(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                            ): RouteAnswer = RouteAnswer.Unreachable

                            override suspend fun traceRoute(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                                vehicle: VehicleProfile,
                                stopIndices: Set<Int>,
                            ): RouteAnswer = RouteAnswer.Found(atChDeRoute, "https://v.test")
                        },
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    timeSource = atFakeTime,
                    bootTime = atFakeTime,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { true },
                    cameraWarnings = { true },
                    camerasOnRoute = { r, rules -> routeCameras(r.points, atChDeCams, rules, if (rules) borders else null) },
                )
            val atTrack = OpenTrack(Track("AT-CH-DE", listOf(atChDePoints)), "AT-CH-DE", openedAt = 2L, mode = TravelMode.Car)
            atController.startSavedRoute(atTrack, TravelMode.Car, atChDePoints.first())
            advanceUntilIdle()

            // In Austria approaching AT camera -> warns.
            atFakeTime += 120.seconds
            atController.guide(GeoPoint(47.50600, 9.72740), age = 0.seconds)
            assertFalse(
                atController.directions.value
                    ?.progress
                    ?.offRoute == true,
            )
            assertTrue(
                (
                    atController.directions.value
                        ?.progress
                        ?.along ?: 0.0
                ) > 1_000.0,
            )
            val inAt = assertNotNull(atController.directions.value?.cameraWarning, "expected warning in Austria")
            assertEquals(CameraKind.Speed, inAt.kind)

            // In Switzerland -> moves along route, no warning.
            atFakeTime += 600.seconds
            atController.guide(GeoPoint(47.45550, 9.63950), age = 0.seconds)
            assertFalse(
                atController.directions.value
                    ?.progress
                    ?.offRoute == true,
            )
            assertTrue(
                (
                    atController.directions.value
                        ?.progress
                        ?.along ?: 0.0
                ) > 9_000.0,
            )
            assertNull(atController.directions.value?.cameraWarning, "expected no warning in Switzerland")

            // In Germany -> moves along route, no warning.
            atFakeTime += 600.seconds
            atController.guide(GeoPoint(47.54600, 9.68740), age = 0.seconds)
            assertFalse(
                atController.directions.value
                    ?.progress
                    ?.offRoute == true,
            )
            assertTrue(
                (
                    atController.directions.value
                        ?.progress
                        ?.along ?: 0.0
                ) > 19_000.0,
            )
            assertNull(atController.directions.value?.cameraWarning, "expected no warning in Germany")

            // B. France (Strasbourg) -> Germany (Kehl) -> Switzerland (Basel)
            val frDeChPoints =
                listOf(
                    GeoPoint(48.57200, 7.77000), // Strasbourg FR
                    GeoPoint(48.57200, 7.82500), // Kehl DE (inside FR danger-zone 4 km span)
                    GeoPoint(47.55960, 7.58860), // Basel CH
                )
            val frDeChRoute = straightCarRoute(frDeChPoints)
            val frDeChCams =
                cameras(
                    "C\tn:10\t48.57200\t7.79300\tspeed\t50\t\t\t\tz", // FR danger zone
                    "C\tn:11\t48.57200\t7.82350\tspeed\t50\t\t\t\tw", // DE
                    "C\tn:12\t47.56200\t7.59000\tspeed\t50\t\t\t\th", // CH
                )
            val frFakeTime = kotlin.time.TestTimeSource()
            val frController =
                DirectionsController(
                    routing =
                        object : Routing, TraceRouteRouting {
                            override suspend fun route(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                            ): RouteAnswer = RouteAnswer.Unreachable

                            override suspend fun traceRoute(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                                vehicle: VehicleProfile,
                                stopIndices: Set<Int>,
                            ): RouteAnswer = RouteAnswer.Found(frDeChRoute, "https://v.test")
                        },
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    timeSource = frFakeTime,
                    bootTime = frFakeTime,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { true },
                    cameraWarnings = { true },
                    camerasOnRoute = { r, rules -> routeCameras(r.points, frDeChCams, rules, if (rules) borders else null) },
                )
            val frTrack = OpenTrack(Track("FR-DE-CH", listOf(frDeChPoints)), "FR-DE-CH", openedAt = 3L, mode = TravelMode.Car)
            frController.startSavedRoute(frTrack, TravelMode.Car, frDeChPoints.first())
            advanceUntilIdle()

            // In France -> Danger zone warning (not exact spot).
            frFakeTime += 120.seconds
            frController.guide(GeoPoint(48.57200, 7.79000), age = 0.seconds)
            assertFalse(
                frController.directions.value
                    ?.progress
                    ?.offRoute == true,
            )
            assertTrue(
                (
                    frController.directions.value
                        ?.progress
                        ?.along ?: 0.0
                ) > 1_000.0,
            )
            val inFr = assertNotNull(frController.directions.value?.cameraWarning, "expected danger zone in France")
            assertNull(inFr.kind)

            // In Kehl (DE) -> no warning despite overlapping FR 4 km danger zone and DE camera.
            frFakeTime += 120.seconds
            frController.guide(GeoPoint(48.57200, 7.82200), age = 0.seconds)
            assertFalse(
                frController.directions.value
                    ?.progress
                    ?.offRoute == true,
            )
            assertTrue(
                (
                    frController.directions.value
                        ?.progress
                        ?.along ?: 0.0
                ) > 3_500.0,
            )
            assertNull(frController.directions.value?.cameraWarning, "expected no warning in Germany")

            // In Basel (CH) -> no warning.
            frFakeTime += 2_000.seconds
            frController.guide(interpolateGeoPoint(frDeChPoints[1], frDeChPoints[2], 0.995), age = 0.seconds)
            assertFalse(
                frController.directions.value
                    ?.progress
                    ?.offRoute == true,
            )
            assertTrue(
                (
                    frController.directions.value
                        ?.progress
                        ?.along ?: 0.0
                ) > 110_000.0,
            )
            assertNull(frController.directions.value?.cameraWarning, "expected no warning in Switzerland")
        }

    @Test
    fun lineOnlySavedCarRouteHasNoCamerasOrWarningsAndResolveClearsPreviousCameras() =
        runTest {
            val points = listOf(GeoPoint(47.0, 8.000), GeoPoint(47.0, 8.020))
            val matchedRoute = straightCarRoute(points)
            val all = cameras("C\tn:1\t47.00000\t8.01000\tspeed\t50\t\t\t\t")
            var matchSucceeds = false
            val fakeTime = kotlin.time.TestTimeSource()
            val health = ServiceHealth()
            val controller =
                DirectionsController(
                    routing =
                        object : Routing, TraceRouteRouting {
                            override suspend fun route(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                            ): RouteAnswer = RouteAnswer.Unreachable

                            override suspend fun traceRoute(
                                points: List<GeoPoint>,
                                mode: TravelMode,
                                vehicle: VehicleProfile,
                                stopIndices: Set<Int>,
                            ): RouteAnswer =
                                if (matchSucceeds) {
                                    RouteAnswer.Found(matchedRoute, "https://v.test")
                                } else {
                                    RouteAnswer.Unreachable
                                }
                        },
                    scope = this,
                    work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                    health = health,
                    timeSource = fakeTime,
                    bootTime = fakeTime,
                    emissionZonesProvider = { emptyList() },
                    cameraRulesByCountry = { true },
                    cameraWarnings = { true },
                    camerasOnRoute = { r, rules ->
                        routeCameras(r.points, all, rules, if (rules) dummyBordersOutsideRoute else null)
                    },
                )
            val track = OpenTrack(Track("Line only", listOf(points)), "Line only", openedAt = 4L, mode = TravelMode.Car)
            controller.startSavedRoute(track, TravelMode.Car, points.first())
            advanceUntilIdle()

            val lineDir = assertNotNull(controller.directions.value)
            assertTrue(lineDir.savedRoute?.lineOnly == true)
            assertNull(lineDir.cameras, "line-only route must not carry cameras")
            assertNull(lineDir.cameraWarning, "line-only route must not carry cameraWarning")

            // Approaching the camera along the line-only route must never warn, even if rules or warnings are toggled.
            fakeTime += 60.seconds
            controller.guide(GeoPoint(47.0, 8.0085), age = 0.seconds)
            assertNull(controller.directions.value?.cameraWarning)
            controller.onCameraRulesChanged(false)
            controller.onCameraWarningsChanged(true)
            advanceUntilIdle()
            assertNull(controller.directions.value?.cameras, "rules toggle must not populate cameras on line-only route")
            assertNull(controller.directions.value?.cameraWarning)

            // Retry while still offline (resolveSavedRoute) keeps cameras and cameraWarning null.
            try {
                OfflineMode.set(true)
                health.tryAgain()
                advanceUntilIdle()
                val retried = assertNotNull(controller.directions.value)
                assertTrue(retried.savedRoute?.lineOnly == true)
                assertNull(retried.cameras)
                assertNull(retried.cameraWarning)
            } finally {
                OfflineMode.set(false)
            }

            // Retry once back online (resolveSavedRoute) matches the road, populates cameras, and warns ahead of the camera.
            matchSucceeds = true
            health.tryAgain()
            advanceUntilIdle()
            val matched = assertNotNull(controller.directions.value)
            assertFalse(matched.savedRoute?.lineOnly == true)
            assertNotNull(matched.cameras)
            fakeTime += 60.seconds
            controller.guide(GeoPoint(47.0, 8.0085), age = 0.seconds)
            assertNotNull(controller.directions.value?.cameraWarning)
        }

    @Test
    fun savedCarRouteNeverWarnsWhileOffTheLineOnContinueApproachFailureOrFirstOffLineFix() =
        runTest {
            val points =
                listOf(
                    GeoPoint(47.0, 8.0000),
                    GeoPoint(47.0, 8.0200),
                )
            val route = straightCarRoute(points)
            // Camera ~200 m after the start of the saved line.
            val nearStartCams = cameras("C\tn:1\t47.00000\t8.00265\tspeed\t50\t\t\t\t")
            val farAway = GeoPoint(47.045, 8.0000) // ~5 km north of the start

            fun newController(
                fakeTime: kotlin.time.TestTimeSource,
                routeResult: RouteAnswer,
            ) = DirectionsController(
                routing =
                    object : Routing, TraceRouteRouting {
                        override suspend fun route(
                            points: List<GeoPoint>,
                            mode: TravelMode,
                        ): RouteAnswer = routeResult

                        override suspend fun traceRoute(
                            points: List<GeoPoint>,
                            mode: TravelMode,
                            vehicle: VehicleProfile,
                            stopIndices: Set<Int>,
                        ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")
                    },
                scope = this,
                work = coroutineContext[ContinuationInterceptor] as CoroutineDispatcher,
                timeSource = fakeTime,
                bootTime = fakeTime,
                emissionZonesProvider = { emptyList() },
                cameraRulesByCountry = { true },
                cameraWarnings = { true },
                camerasOnRoute = { r, rules ->
                    routeCameras(r.points, nearStartCams, rules, if (rules) dummyBordersOutsideRoute else null)
                },
            )

            // 1. Approach not found when starting 5 km away from the line: no warning despite camera 200 m after start.
            val startFailTime = kotlin.time.TestTimeSource()
            val startFailController = newController(startFailTime, RouteAnswer.Unreachable)
            val track = OpenTrack(Track("Near start cam", listOf(points)), "Near start cam", openedAt = 5L, mode = TravelMode.Car)
            startFailController.startSavedRoute(track, TravelMode.Car, farAway)
            advanceUntilIdle()
            val failedApproachState = assertNotNull(startFailController.directions.value)
            assertFalse(failedApproachState.savedRoute?.lineOnly == true)
            assertNotNull(failedApproachState.cameras)
            assertTrue((failedApproachState.progress?.offBy ?: 0.0) > 4_000.0)
            assertFalse(failedApproachState.progress?.offRoute == true)
            assertNull(failedApproachState.cameraWarning, "unreached start without approach must not warn")

            // 2. Offline Continue from here 5 km from the line -> no warning;
            //    first position off the line behind an active warning -> none; back on the line -> warning comes.
            val continueTime = kotlin.time.TestTimeSource()
            val controller = newController(continueTime, RouteAnswer.Unreachable)
            controller.startSavedRoute(track, TravelMode.Car, GeoPoint(47.0, 8.0002))
            advanceUntilIdle()
            assertNotNull(controller.directions.value?.cameraWarning, "expected active warning while on line behind camera")

            // First position off the line (> 50 m, before REROUTE_AFTER_FIXES = 2 sets offRoute = true): clears immediately.
            continueTime += 5.seconds
            controller.guide(GeoPoint(47.0020, 8.0002), age = 0.seconds)
            val firstOffFix = assertNotNull(controller.directions.value)
            assertFalse(firstOffFix.progress?.offRoute == true)
            assertTrue((firstOffFix.progress?.offBy ?: 0.0) > 50.0)
            assertNull(firstOffFix.cameraWarning, "first off-line position must clear camera warning immediately")

            // Back on the line behind the camera: warning comes back.
            continueTime += 5.seconds
            controller.guide(GeoPoint(47.0, 8.0005), age = 0.seconds)
            val backOnLine = assertNotNull(controller.directions.value)
            assertFalse(backOnLine.progress?.offRoute == true)
            assertNotNull(backOnLine.cameraWarning, "returning onto the line behind the camera must warn again")

            // Offline Continue from here 5 km away from the line: held at along = 0.0 with offRoute = false, must not warn.
            try {
                OfflineMode.set(true)
                controller.routeAgainFrom(farAway)
                advanceUntilIdle()
                val offlineContinued = assertNotNull(controller.directions.value)
                assertFalse(offlineContinued.savedRoute?.lineOnly == true)
                assertNotNull(offlineContinued.cameras)
                assertTrue((offlineContinued.progress?.offBy ?: 0.0) > 4_000.0)
                assertFalse(offlineContinued.progress?.offRoute == true)
                assertNull(offlineContinued.cameraWarning, "offline Continue from here 5 km away must not warn")
            } finally {
                OfflineMode.set(false)
            }

            // Reaching the line behind the camera after offline Continue from here brings the warning.
            continueTime += 600.seconds
            controller.guide(GeoPoint(47.0, 8.0008), age = 0.seconds)
            val joinedOnLine = assertNotNull(controller.directions.value)
            assertFalse(joinedOnLine.progress?.offRoute == true)
            assertNotNull(joinedOnLine.cameraWarning, "getting onto the line after offline Continue from here must warn")
        }

    @Test
    fun theWarningKeepsTheDotWithTheCameraAndTheDistanceWithItsUnit() {
        // A wrapped warning at 200 % font ends a line with "camera ·" and keeps "350 m" whole.
        assertEquals(
            "Speed and red light camera\u00A0· 350\u00A0m",
            cameraWarningText(CameraWarning("c", CameraKind.SpeedAndRedLight, metersAhead = 350.0, maxSpeed = 50)),
        )
        assertEquals("Speed camera\u00A0· 250\u00A0m", cameraWarningText(CameraWarning("c", CameraKind.Speed, metersAhead = 250.0)))
        assertEquals("Red light camera\u00A0· 80\u00A0m", cameraWarningText(CameraWarning("c", CameraKind.RedLight, metersAhead = 80.0)))
        assertEquals(
            "Average speed zone\u00A0· 1.2\u00A0km left",
            cameraWarningText(CameraWarning("c", CameraKind.AverageSpeed, metersAhead = 1_200.0, inZone = true)),
        )
        assertEquals(
            "Average speed zone\u00A0· 1.2\u00A0km",
            cameraWarningText(CameraWarning("c", CameraKind.AverageSpeed, metersAhead = 1_200.0)),
        )
    }
}
