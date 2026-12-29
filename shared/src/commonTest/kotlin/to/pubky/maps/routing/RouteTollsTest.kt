package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteTollsTest {
    private val hb = GeoPoint(47.3779, 8.5403)
    private val kunsthaus = GeoPoint(47.3702, 8.5486)

    @Test
    fun routeTollLineHandlesPendingVignettesTwoListsCountryRulesAndUncoveredTolls() {
        val tolled = Route(listOf(hb, kunsthaus), 120.0, 1_500.0, hasToll = true)
        val free = Route(listOf(hb, kunsthaus), 120.0, 1_500.0, hasToll = false)
        val carDefault = Directions("osm:node/1", kunsthaus, TravelMode.Car, hb, RouteStatus.Found(tolled, "s"))

        // Pending trace hides the toll line until trace attributes settle.
        assertNull(routeTollLine(carDefault.copy(tollsPending = true), tolled))
        assertNull(routeTollLine(carDefault.copy(status = RouteStatus.Found(free, "s")), free))

        // Unresolved trace falls back to plain "Includes tolls" with no step "Toll" tags.
        assertEquals("Includes tolls", routeTollLine(carDefault, tolled))
        assertEquals(
            "Tolls on route — could not avoid",
            routeTollLine(carDefault.copy(vehicle = VehicleProfile(avoidTolls = true)), tolled),
        )

        // List 1 (CH, CZ, SK, SI, HU) -> "Motorway vignette needed"
        for (cc in listOf("CH", "CZ", "SK", "SI", "HU")) {
            val vignette = carDefault.copy(routeCountries = setOf(cc), tolledCountries = setOf(cc))
            assertEquals("Motorway vignette needed", routeTollLine(vignette, tolled), cc)
            assertEquals(
                "Motorway vignette needed — could not avoid",
                routeTollLine(vignette.copy(vehicle = VehicleProfile(avoidTolls = true)), tolled),
                cc,
            )
        }

        // List 2 (AT, RO, BG, MD) -> "Vignette or toll needed"
        for (cc in listOf("AT", "RO", "BG", "MD")) {
            val mixed = carDefault.copy(routeCountries = setOf(cc), tolledCountries = setOf(cc))
            assertEquals("Vignette or toll needed", routeTollLine(mixed, tolled), cc)
            assertEquals(
                "Vignette or toll needed — could not avoid",
                routeTollLine(mixed.copy(vehicle = VehicleProfile(avoidTolls = true)), tolled),
                cc,
            )
        }

        // List 1 + List 2 combined without outside tolls -> "Vignette or toll needed"
        assertEquals(
            "Vignette or toll needed",
            routeTollLine(carDefault.copy(routeCountries = setOf("AT", "SK"), tolledCountries = setOf("AT", "SK")), tolled),
        )

        // List 1/2 + non-list country -> "Includes tolls"
        assertEquals(
            "Includes tolls",
            routeTollLine(carDefault.copy(routeCountries = setOf("AT", "IT"), tolledCountries = setOf("AT", "IT")), tolled),
        )

        // Vehicle rules preserve uncovered tolled countries (e.g. AT > 3.5 t + IT).
        val heavyMotorhome = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.9, weightTonnes = 4.2)
        assertEquals(
            "Over 3.5 t: GO-Box or toll needed in Austria · Includes tolls",
            routeTollLine(
                carDefault.copy(vehicle = heavyMotorhome, routeCountries = setOf("AT", "IT"), tolledCountries = setOf("AT", "IT")),
                tolled,
            ),
        )
        assertEquals(
            "Over 3.5 t: GO-Box or toll needed in Austria · Tolls on route — could not avoid",
            routeTollLine(
                carDefault.copy(
                    vehicle = heavyMotorhome.copy(avoidTolls = true),
                    routeCountries = setOf("AT", "IT"),
                    tolledCountries = setOf("AT", "IT"),
                ),
                tolled,
            ),
        )

        // CH + FR on heavy motorhome: both CH and FR covered by country rules (weight > 3.5 t triggers Class 3 in France).
        assertEquals(
            "Over 3.5 t: Swiss heavy vehicle charge applies · Tolls, class 3 in France",
            routeTollLine(
                carDefault.copy(vehicle = heavyMotorhome, routeCountries = setOf("CH", "FR"), tolledCountries = setOf("FR")),
                tolled,
            ),
        )
        // CH + FR on tall <= 3.5 t motorhome triggers FR Class 2 while keeping CH motorway vignette.
        val tallLightMotorhome = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.9, weightTonnes = 3.2)
        assertEquals(
            "Tolls, class 2 in France · Motorway vignette needed",
            routeTollLine(
                carDefault.copy(vehicle = tallLightMotorhome, routeCountries = setOf("CH", "FR"), tolledCountries = setOf("CH", "FR")),
                tolled,
            ),
        )

        // CH free roads still trigger Swiss heavy charge > 3.5 t, without adding "Includes tolls".
        assertEquals(
            "Over 3.5 t: Swiss heavy vehicle charge applies",
            routeTollLine(
                carDefault.copy(
                    status = RouteStatus.Found(free, "s"),
                    vehicle = heavyMotorhome,
                    routeCountries = setOf("CH"),
                    tolledCountries = emptySet(),
                ),
                free,
            ),
        )

        // DE/BE HGV rules trigger only for Van > 3.5 t, not Motorhome.
        val heavyVan = VehicleProfile(kind = VehicleKind.Van, weightTonnes = 4.2)
        assertEquals(
            "Over 3.5 t van: German truck toll may apply · Over 3.5 t van: Belgian truck toll may apply",
            routeTollLine(
                carDefault.copy(
                    status = RouteStatus.Found(free, "s"),
                    vehicle = heavyVan,
                    routeCountries = setOf("DE", "BE"),
                ),
                free,
            ),
        )
        assertNull(
            routeTollLine(
                carDefault.copy(
                    status = RouteStatus.Found(free, "s"),
                    vehicle = heavyMotorhome,
                    routeCountries = setOf("DE", "BE"),
                ),
                free,
            ),
        )

        // Bike/Walk hide all car toll rules.
        assertNull(routeTollLine(carDefault.copy(mode = TravelMode.Bike, tolledCountries = setOf("FR")), tolled))
        assertNull(routeTollLine(carDefault.copy(mode = TravelMode.Walk, tolledCountries = setOf("FR")), tolled))
    }

    @Test
    fun shouldTraceTollsCoversCarTollsOrHeavyVehiclesOnly() {
        val tolled = Route(listOf(hb, kunsthaus), 120.0, 1_500.0, hasToll = true)
        val free = Route(listOf(hb, kunsthaus), 120.0, 1_500.0, hasToll = false)
        assertTrue(shouldTraceTolls(TravelMode.Car, null, tolled))
        assertFalse(shouldTraceTolls(TravelMode.Car, null, free))
        assertFalse(shouldTraceTolls(TravelMode.Car, VehicleProfile(weightTonnes = 3.5), free))
        assertTrue(shouldTraceTolls(TravelMode.Car, VehicleProfile(weightTonnes = 3.6), free))
        assertFalse(shouldTraceTolls(TravelMode.Bike, VehicleProfile(weightTonnes = 4.2), tolled))
        assertFalse(shouldTraceTolls(TravelMode.Walk, VehicleProfile(weightTonnes = 4.2), tolled))
    }

    @Test
    fun isStepTolledRequiresResolvedTraceOutsideLists1And2AndThreshold() {
        val step0 = RouteStep("Drive.", Turn.Depart, 300.0, hb, shapeIndex = 0, toll = false)
        val step1 = RouteStep("Take highway.", Turn.Merge, 1_000.0, hb, shapeIndex = 1, toll = true)
        val tolledRoute =
            Route(listOf(hb, GeoPoint(47.374, 8.544), kunsthaus), 120.0, 1_300.0, steps = listOf(step0, step1), hasToll = true)
        val base = Directions("osm:node/1", kunsthaus, TravelMode.Car, hb, RouteStatus.Found(tolledRoute, "s"))

        assertFalse(isStepTolled(base.copy(tollsPending = true, nonVignetteTollSteps = setOf(1)), 1, step1))
        assertFalse(isStepTolled(base.copy(nonVignetteTollSteps = null), 1, step1))
        assertFalse(isStepTolled(base.copy(nonVignetteTollSteps = setOf(1)), 0, step0))
        assertTrue(isStepTolled(base.copy(nonVignetteTollSteps = setOf(1)), 1, step1))
        assertFalse(isStepTolled(base.copy(mode = TravelMode.Bike, nonVignetteTollSteps = setOf(1)), 1, step1))
    }

    @Test
    fun analyzeTraceTollsAppliesThresholdsForCountriesAndSteps() {
        val p0 = hb
        val p1 = GeoPoint(47.375, 8.542)
        val p2 = GeoPoint(47.373, 8.545)
        val p3 = GeoPoint(47.371, 8.547)
        val p4 = kunsthaus
        val route =
            Route(
                points = listOf(p0, p1, p2, p3, p4),
                seconds = 600.0,
                meters = 6_000.0,
                steps =
                    listOf(
                        RouteStep("Short French toll step (>= 50%).", Turn.Depart, 300.0, p0, shapeIndex = 0, toll = true),
                        RouteStep("Spill AT + small IT (< 0.5 km, < 50%).", Turn.Straight, 2_000.0, p1, shapeIndex = 1, toll = true),
                        RouteStep("Half-km IT ramp on long step.", Turn.Straight, 3_200.0, p2, shapeIndex = 2, toll = true),
                        RouteStep("Vignette CH step.", Turn.Straight, 500.0, p3, shapeIndex = 3, toll = true),
                        RouteStep("Arrive.", Turn.Arrive, 0.0, p4, shapeIndex = 4, toll = false),
                    ),
                hasToll = true,
            )
        val edges =
            listOf(
                // Step 0: 0.2 km FR tolled / 0.3 km (>= 50%, < 0.5 km) -> Toll tag; FR < 0.5 km ignored once larger country qualifies.
                ValhallaTraceEdge(toll = true, lengthKm = 0.20, beginShapeIndex = 0, endShapeIndex = 1, countryCode = "FR"),
                // Step 1: 1.7 km AT tolled + 0.3 km IT tolled / 2.0 km -> IT share 0.3 km (< 0.5 km and < 50%) -> NO Toll tag.
                ValhallaTraceEdge(toll = true, lengthKm = 1.70, beginShapeIndex = 1, endShapeIndex = 2, countryCode = "AT"),
                ValhallaTraceEdge(toll = true, lengthKm = 0.30, beginShapeIndex = 1, endShapeIndex = 2, countryCode = "IT"),
                // Step 2: 2.7 km free DE + 0.5 km IT tolled -> >= 0.5 km outside Lists -> Step 2 marked Toll!
                ValhallaTraceEdge(toll = false, lengthKm = 2.70, beginShapeIndex = 2, endShapeIndex = 3, countryCode = "DE"),
                ValhallaTraceEdge(toll = true, lengthKm = 0.50, beginShapeIndex = 2, endShapeIndex = 3, countryCode = "IT"),
                // Step 3: 0.45 km CH tolled (< 0.5 km CH free+tolled total -> CH omitted from both sets).
                ValhallaTraceEdge(toll = true, lengthKm = 0.45, beginShapeIndex = 3, endShapeIndex = 4, countryCode = "CH"),
            )
        val geo = analyzeTraceTolls(route, edges)
        assertEquals(setOf("AT", "IT", "DE"), geo.routeCountries)
        assertEquals(setOf("AT", "IT"), geo.tolledCountries)
        assertEquals(setOf(0, 2), geo.nonVignetteTollSteps)

        // When no tolled country reaches 0.5 km, only the maximum-length country qualifies (Herrentunnel / short toll gate).
        val shortTunnelGeo =
            analyzeTraceTolls(
                route,
                listOf(
                    ValhallaTraceEdge(toll = true, lengthKm = 0.30, beginShapeIndex = 0, endShapeIndex = 1, countryCode = "DE"),
                    ValhallaTraceEdge(toll = true, lengthKm = 0.05, beginShapeIndex = 1, endShapeIndex = 2, countryCode = "DK"),
                ),
            )
        assertEquals(setOf("DE"), shortTunnelGeo.tolledCountries)
    }

    @Test
    fun buildTraceTollSlicesAndSplitTraceRangeHonorPointDistanceAndStepCaps() {
        // > 16,000 points (e.g. 16,500) splits at MAX_TRACE_POINTS with 1-point overlap.
        val manyPoints = List(16_500) { i -> GeoPoint(47.0 + i * 0.00001, 8.0) }
        val pointChunks = splitTraceRange(manyPoints, 0, manyPoints.lastIndex)
        assertEquals(listOf(0..14_999, 14_999..16_499), pointChunks)
        assertEquals(15_000, pointChunks[0].last - pointChunks[0].first + 1)

        // > 1,000 km path with few points splits under MAX_TRACE_METERS (800 km) with 1-point overlap.
        val sparseLongPoints = List(121) { i -> GeoPoint(45.0, 0.0 + i * 0.14) } // ~1,320 km total (~11 km/step)
        val distanceChunks = splitTraceRange(sparseLongPoints, 0, sparseLongPoints.lastIndex)
        assertTrue(distanceChunks.size >= 2, "Expected distance split under 800 km, got $distanceChunks")
        assertEquals(distanceChunks[0].last, distanceChunks[1].first)
        for (chunk in distanceChunks) {
            var chunkMeters = 0.0
            for (idx in chunk.first until chunk.last) {
                chunkMeters += metersBetween(sparseLongPoints[idx], sparseLongPoints[idx + 1])
            }
            assertTrue(chunkMeters <= MAX_TRACE_METERS, "Chunk $chunk exceeded 800 km: $chunkMeters")
        }

        // Non-heavy car route with tolled steps traces ONLY tolled stretches, whereas heavy routes trace full legs.
        val pts = List(300) { i -> GeoPoint(47.0 + i * 0.001, 8.0) }
        val route =
            Route(
                points = pts,
                seconds = 1_800.0,
                meters = 30_000.0,
                steps =
                    listOf(
                        RouteStep("Free highway.", Turn.Depart, 10_000.0, pts[0], shapeIndex = 0, toll = false),
                        RouteStep("Short toll gate.", Turn.Straight, 1_000.0, pts[250], shapeIndex = 250, toll = true),
                        RouteStep("Arrive.", Turn.Arrive, 0.0, pts.last(), shapeIndex = 270, toll = false),
                    ),
                legs = listOf(RouteLeg(1_800.0, 30_000.0, 0..2, pts.lastIndex, hasToll = true)),
                hasToll = true,
            )
        val lightSlices = buildTraceTollSlices(route, VehicleProfile.Default)
        assertEquals(listOf(248..272), lightSlices.map { it.range })
        val heavySlices = buildTraceTollSlices(route, VehicleProfile(weightTonnes = 4.2))
        assertEquals(listOf(0..299), heavySlices.map { it.range })
    }

    @Test
    fun splitTraceRangeAndComputeTraceTollsSkipSingleSegmentsOverMaxMeters() =
        runTest {
            val a = GeoPoint(45.0, 0.0)
            val b = GeoPoint(45.0, 1.0) // ~79 km
            val c = GeoPoint(45.0, 13.0) // ~946 km from b (> 800 km)
            val d = GeoPoint(45.0, 14.0) // ~79 km from c

            // Middle over-limit segment splits around the gap without emitting an > 800 km slice.
            val midGap = splitTraceRange(listOf(a, b, c, d), 0, 3)
            assertEquals(listOf(0..1, 2..3), midGap)

            // Leading, trailing, all-over-limit, and maxPoints == 2 single segments over maxMeters are omitted safely.
            assertEquals(listOf(1..2), splitTraceRange(listOf(b, c, d), 0, 2))
            assertEquals(listOf(0..1), splitTraceRange(listOf(a, b, c), 0, 2))
            assertEquals(emptyList(), splitTraceRange(listOf(b, c), 0, 1))
            assertEquals(listOf(0..1, 2..3), splitTraceRange(listOf(a, b, c, d), 0, 3, maxPoints = 2))
            assertEquals(listOf(0..1), splitTraceRange(listOf(a, b, c), 0, 2, maxMeters = 80_000.0))

            // computeTraceTolls classifies the valid road legs around the > 800 km ferry crossing instead of aborting.
            val ferryRoute =
                Route(
                    points = listOf(a, b, c, d),
                    seconds = 40_000.0,
                    meters = 1_104_000.0,
                    steps =
                        listOf(
                            RouteStep("A8.", Turn.Depart, 79_000.0, a, shapeIndex = 0, toll = true),
                            RouteStep("Long ferry.", Turn.Straight, 946_000.0, b, shapeIndex = 1, toll = false),
                            RouteStep("A12.", Turn.Straight, 79_000.0, c, shapeIndex = 2, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, d, shapeIndex = 3, toll = false),
                        ),
                    hasToll = true,
                )
            val seenDistances = ArrayList<Double>()
            val workDispatcher = kotlin.coroutines.coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher
            val traceClient =
                TollTraceRouting { _, encoded ->
                    val decoded = decodePolyline6(encoded)
                    var dist = 0.0
                    for (idx in 0 until decoded.lastIndex) {
                        dist += metersBetween(decoded[idx], decoded[idx + 1])
                    }
                    seenDistances += dist
                    if (dist > MAX_TRACE_METERS) return@TollTraceRouting null
                    val cc = if (decoded.first().lon < 5.0) "FR" else "IT"
                    """{"units":"kilometers","admins":[{"country_code":"$cc"}],""" +
                        """"edges":[{"toll":true,"length":79.0,"begin_shape_index":0,"end_shape_index":${decoded.lastIndex},"end_node":{"admin_index":0}}]}"""
                }
            val geo =
                computeTraceTolls(
                    ferryRoute,
                    "https://trace.example",
                    VehicleProfile(weightTonnes = 4.2),
                    traceClient,
                    workDispatcher,
                )
            assertEquals(2, seenDistances.size)
            assertTrue(seenDistances.all { it <= MAX_TRACE_METERS }, "Expected all slices <= 800 km, got $seenDistances")
            assertEquals(setOf("FR", "IT"), geo?.tolledCountries)
            assertEquals(setOf(0, 2), geo?.nonVignetteTollSteps)
        }

    @Test
    fun computeTraceTollsReassemblesSequentialChunksAndAbortsOnFailure() =
        runTest {
            val pts = List(121) { i -> GeoPoint(45.0, 0.0 + i * 0.14) }
            val route =
                Route(
                    points = pts,
                    seconds = 40_000.0,
                    meters = 1_300_000.0,
                    steps =
                        listOf(
                            RouteStep("A13.", Turn.Depart, 600_000.0, pts[0], shapeIndex = 0, toll = true),
                            RouteStep("A22.", Turn.Straight, 700_000.0, pts[65], shapeIndex = 65, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, pts.last(), shapeIndex = 120, toll = false),
                        ),
                    hasToll = true,
                )
            val seenPolylines = ArrayList<String>()
            val workDispatcher = kotlin.coroutines.coroutineContext[kotlin.coroutines.ContinuationInterceptor] as CoroutineDispatcher
            val twoSliceTrace =
                TollTraceRouting { server, encoded ->
                    assertEquals("https://trace.example", server)
                    seenPolylines += encoded
                    if (seenPolylines.size == 1) {
                        val end = decodePolyline6(encoded).lastIndex
                        """{"units":"kilometers","admins":[{"country_code":"AT"}],""" +
                            """"edges":[{"toll":true,"length":500.0,"begin_shape_index":0,"end_shape_index":$end,"end_node":{"admin_index":0}}]}"""
                    } else {
                        val end = decodePolyline6(encoded).lastIndex
                        """{"units":"kilometers","admins":[{"country_code":"IT"}],""" +
                            """"edges":[{"toll":true,"length":500.0,"begin_shape_index":0,"end_shape_index":$end,"end_node":{"admin_index":0}}]}"""
                    }
                }
            val geo = computeTraceTolls(route, "https://trace.example", VehicleProfile(weightTonnes = 4.2), twoSliceTrace, workDispatcher)
            assertEquals(2, seenPolylines.size)
            assertEquals(setOf("AT", "IT"), geo?.tolledCountries)
            assertEquals(setOf(1), geo?.nonVignetteTollSteps)

            // Failure on any chunk immediately aborts and returns null.
            var calls = 0
            val partialFailTrace =
                TollTraceRouting { _, encoded ->
                    calls += 1
                    if (calls == 1) {
                        val end = decodePolyline6(encoded).lastIndex
                        """{"units":"kilometers","admins":[{"country_code":"AT"}],""" +
                            """"edges":[{"toll":true,"length":500.0,"begin_shape_index":0,"end_shape_index":$end,"end_node":{"admin_index":0}}]}"""
                    } else {
                        null
                    }
                }
            assertNull(
                computeTraceTolls(route, "https://trace.example", VehicleProfile(weightTonnes = 4.2), partialFailTrace, workDispatcher),
            )
        }

    private fun readRoutingFixture(fileName: String): String =
        FileSystem.SYSTEM.read("src/commonTest/fixtures/routing/$fileName".toPath()) { readUtf8() }

    @Test
    fun realValhallaTraceFixturesClassifyEuropeanAndJapaneseRoutesAccurately() {
        fun loadGeo(name: String): Pair<Route, RouteTollGeo> {
            val route = parseValhallaRoute(readRoutingFixture("$name.route.json"))
            val edges = parseValhallaTraceAttributes(readRoutingFixture("$name.trace.json")).edges
            return route to analyzeTraceTolls(route, edges)
        }

        fun checkRoute(
            name: String,
            vehicle: VehicleProfile? = null,
            avoidTolls: Boolean = false,
            expectedLine: String?,
            expectStepTolls: Boolean? = null,
            minStepTolls: Int = 0,
            maxStepTolls: Int = Int.MAX_VALUE,
        ): Pair<Route, RouteTollGeo> {
            val (route, geo) = loadGeo(name)
            val activeVehicle = vehicle ?: if (avoidTolls) VehicleProfile(avoidTolls = true) else null
            val dir =
                Directions(
                    placeUri = "osm:node/1",
                    place = route.points.last(),
                    mode = TravelMode.Car,
                    position = null,
                    from = RouteStart("osm:node/0", route.points.first(), "Start"),
                    status = RouteStatus.Found(route, "https://valhalla1.openstreetmap.de"),
                    vehicle = activeVehicle,
                    tollsPending = false,
                    routeCountries = geo.routeCountries,
                    tolledCountries = geo.tolledCountries,
                    nonVignetteTollSteps = geo.nonVignetteTollSteps,
                )
            assertEquals(expectedLine, routeTollLine(dir, route), "$name toll line")
            val markedSteps = route.steps.indices.count { i -> isStepTolled(dir, i, route.steps[i]) }
            if (expectStepTolls == true) assertTrue(markedSteps > 0, "$name expected marked Toll steps")
            if (expectStepTolls == false) assertEquals(0, markedSteps, "$name expected no marked Toll steps")
            assertTrue(markedSteps in minStepTolls..maxStepTolls, "$name marked steps $markedSteps outside $minStepTolls..$maxStepTolls")
            return route to geo
        }

        // 1. Linz -> Regensburg (AT + DE free) -> AT vignette/toll, no step Toll tag.
        checkRoute("linz-regensburg", expectedLine = "Vignette or toll needed", expectStepTolls = false)

        // 2. Prague -> Nuremberg (CZ + DE free) -> CZ vignette only, no step Toll tag.
        checkRoute("prague-nuremberg", expectedLine = "Motorway vignette needed", expectStepTolls = false)

        // 3. St. Gallen -> Chur (CH motorway) -> vignette only, no step Toll tag.
        checkRoute("st-gallen-chur", expectedLine = "Motorway vignette needed", expectStepTolls = false)

        // 4. Bellinzona -> Chiasso (CH vignette, no Italian border false positive).
        checkRoute("bellinzona-chiasso", expectedLine = "Motorway vignette needed", expectStepTolls = false)

        // 5. Waldshut -> Bad Säckingen stays on the German Rhine bank (DE only, no CH):
        // 4.2 t motorhome gets NO false Swiss heavy vehicle charge; 4.2 t van gets only German HGV notice.
        val (waldshutRoute, waldshutGeo) = loadGeo("waldshut-bad-saeckingen")
        assertFalse(waldshutRoute.hasToll)
        assertTrue(shouldTraceTolls(TravelMode.Car, VehicleProfile(weightTonnes = 4.2), waldshutRoute))
        assertEquals(setOf("DE"), waldshutGeo.routeCountries)
        checkRoute(
            "waldshut-bad-saeckingen",
            vehicle = VehicleProfile(kind = VehicleKind.Motorhome, weightTonnes = 4.2),
            expectedLine = null,
            expectStepTolls = false,
        )
        checkRoute(
            "waldshut-bad-saeckingen",
            vehicle = VehicleProfile(kind = VehicleKind.Van, weightTonnes = 4.2),
            expectedLine = "Over 3.5 t van: German truck toll may apply",
            expectStepTolls = false,
        )

        // 6. Mittersill -> Matrei (Felbertauerntunnel AT section toll): List 2 for <=3.5 t, GO-Box/toll in Austria for >3.5 t.
        checkRoute("mittersill-matrei", expectedLine = "Vignette or toll needed", expectStepTolls = false)
        checkRoute(
            "mittersill-matrei",
            vehicle = VehicleProfile(kind = VehicleKind.Motorhome, weightTonnes = 4.2),
            expectedLine = "Over 3.5 t: GO-Box or toll needed in Austria",
            expectStepTolls = false,
        )

        // 7. Innsbruck -> Bolzano (AT + IT): "Includes tolls" (car) or AT GO-Box + IT; only IT steps get "Toll".
        val (brennerRoute, brennerGeo) = checkRoute("innsbruck-bolzano", expectedLine = "Includes tolls", expectStepTolls = true)
        assertTrue(setOf("AT", "IT").all { it in brennerGeo.tolledCountries })
        assertTrue((brennerGeo.nonVignetteTollSteps?.size ?: 0) < brennerRoute.steps.count { it.toll })
        checkRoute(
            "innsbruck-bolzano",
            vehicle = VehicleProfile(kind = VehicleKind.Motorhome, weightTonnes = 4.2),
            expectedLine = "Over 3.5 t: GO-Box or toll needed in Austria · Includes tolls",
            expectStepTolls = true,
        )

        // 8. Geneva -> Lyon (CH free + FR tolled): "Includes tolls" (car), CH heavy + FR class 3 (4.2 t),
        // and FR class 2 (3.2 t); only FR steps get "Toll".
        val (_, chFrGeo) = checkRoute("geneva-lyon", expectedLine = "Includes tolls", expectStepTolls = true)
        assertEquals(setOf("CH", "FR"), chFrGeo.routeCountries)
        assertEquals(setOf("FR"), chFrGeo.tolledCountries)
        checkRoute(
            "geneva-lyon",
            vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.9, weightTonnes = 4.2),
            expectedLine = "Over 3.5 t: Swiss heavy vehicle charge applies · Tolls, class 3 in France",
            expectStepTolls = true,
        )
        checkRoute(
            "geneva-lyon",
            vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.9, weightTonnes = 3.2),
            expectedLine = "Tolls, class 2 in France",
            expectStepTolls = true,
        )

        // 9. Herrentunnel (short <0.5 km DE bridge/tunnel toll) -> "Includes tolls" and step marked Toll.
        checkRoute("herrentunnel", expectedLine = "Includes tolls", expectStepTolls = true)

        // 10. Giurgiu -> Ruse (RO + BG bridge toll) -> "Vignette or toll needed", no step Toll tag.
        checkRoute("giurgiu-ruse", expectedLine = "Vignette or toll needed", expectStepTolls = false)

        // 11. Tokyo -> Osaka (JP) -> "Includes tolls", Japanese tollway steps marked Toll.
        checkRoute("tokyo-osaka", expectedLine = "Includes tolls", expectStepTolls = true)

        // 12. Basel -> Freiburg (short CH motorway + DE free) -> "Motorway vignette needed", no step Toll tag.
        checkRoute("basel-freiburg", expectedLine = "Motorway vignette needed", expectStepTolls = false)

        // 13. Ljubljana -> Zagreb (SI + HR): "Includes tolls", only HR steps marked Toll (SI steps omitted).
        val (siHrRoute, siHrGeo) = checkRoute("ljubljana-zagreb", expectedLine = "Includes tolls", expectStepTolls = true)
        assertEquals(setOf("SI", "HR"), siHrGeo.tolledCountries)
        assertTrue((siHrGeo.nonVignetteTollSteps?.size ?: 0) < siHrRoute.steps.count { it.toll })

        // 14. Vienna -> Bratislava (AT + SK): "Vignette or toll needed", no step Toll tag.
        checkRoute("vienna-bratislava", expectedLine = "Vignette or toll needed", expectStepTolls = false)

        // 15. Budapest -> Arad (unresolved trace fallback): "Includes tolls" and zero steps marked Toll.
        val aradRoute = parseValhallaRoute(readRoutingFixture("budapest-arad.route.json"))
        val aradDir =
            Directions(
                placeUri = "osm:node/1",
                place = aradRoute.points.last(),
                mode = TravelMode.Car,
                position = null,
                from = RouteStart("osm:node/0", aradRoute.points.first(), "Budapest"),
                status = RouteStatus.Found(aradRoute, "https://valhalla1.openstreetmap.de"),
                tollsPending = false,
                nonVignetteTollSteps = null,
            )
        assertTrue(aradRoute.hasToll)
        assertEquals("Includes tolls", routeTollLine(aradDir, aradRoute))
        assertEquals(0, aradRoute.steps.indices.count { i -> isStepTolled(aradDir, i, aradRoute.steps[i]) })
    }
}
