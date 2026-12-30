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
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

class RouteCamerasTest {
    // A straight road east along 47° N, about 1.5 km (0.02° of longitude).
    private val eastbound = listOf(GeoPoint(47.0, 8.0), GeoPoint(47.0, 8.01), GeoPoint(47.0, 8.02))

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
            assertTrue(countRulesIn(52.3, 13.0, 52.7, 13.8, CameraCountryRule.Show) >= 10, "Berlin DE")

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
    fun guidanceSkipsCameraCheckAndRulesToggleReevaluatesPlannedCarRoute() =
        runTest {
            val route = Route(eastbound, seconds = 120.0, meters = 1_500.0)
            var routeCalls = 0
            val routing =
                object : Routing {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer {
                        routeCalls++
                        return RouteAnswer.Found(route, "https://v.test")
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

            // Starting guidance clears cameras and does not run camera checks on reroutes.
            controller.startGuidance(eastbound.first())
            advanceUntilIdle()
            assertNull(controller.directions.value?.cameras)
            val checksBeforeReroute = cameraChecks
            controller.guide(GeoPoint(47.005, 8.005))
            controller.guide(GeoPoint(47.006, 8.005))
            advanceUntilIdle()
            assertEquals(checksBeforeReroute, cameraChecks)

            // Ending guidance restores camera count on the planned route.
            controller.endGuidance()
            advanceUntilIdle()
            assertEquals("1 speed camera on the way", routeCameraLine(controller.directions.value?.cameras))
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
    fun aRouteOverTheDateLineSkipsThatSegment() {
        val all = cameras("C\tn:1\t-16.50000\t179.99000\tspeed\t\t\t\t\t")
        val overTheLine = listOf(GeoPoint(-16.5, 179.98), GeoPoint(-16.5, -179.98))
        assertTrue(routeCameras(overTheLine, all).isEmpty)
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

    private fun abs(x: Double) = kotlin.math.abs(x)
}
