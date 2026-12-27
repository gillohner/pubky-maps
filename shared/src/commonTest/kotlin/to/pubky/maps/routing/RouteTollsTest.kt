package to.pubky.maps.routing

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.CountryLanguages
import to.pubky.maps.search.registerTestSearchAssets
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteTollsTest {
    private val hb = GeoPoint(47.3779, 8.5403)
    private val kunsthaus = GeoPoint(47.3702, 8.5486)

    @Test
    fun routeTollLineHandlesVignettesCountryRulesUnavoidedAndNonCar() {
        val tolled = Route(listOf(hb, kunsthaus), 120.0, 1_500.0, hasToll = true)
        val free = Route(listOf(hb, kunsthaus), 120.0, 1_500.0, hasToll = false)

        val carDefault = Directions("osm:node/1", kunsthaus, TravelMode.Car, hb, RouteStatus.Found(tolled, "s"))
        assertEquals("Includes tolls", routeTollLine(carDefault, tolled))
        assertNull(routeTollLine(carDefault.copy(status = RouteStatus.Found(free, "s")), free))

        val carVignette = carDefault.copy(routeCountries = setOf("CH"), tolledCountries = setOf("CH"))
        assertEquals("Motorway vignette needed", routeTollLine(carVignette, tolled))
        assertEquals(
            "Motorway vignette needed — could not avoid",
            routeTollLine(carVignette.copy(vehicle = VehicleProfile(avoidTolls = true)), tolled),
        )

        val carAvoidTolls = carDefault.copy(vehicle = VehicleProfile(avoidTolls = true))
        assertEquals("Tolls on route — could not avoid", routeTollLine(carAvoidTolls, tolled))

        // Country rules replace generic toll/vignette text and join multiple countries with " · ".
        val heavyChFr =
            carAvoidTolls.copy(
                vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, weightTonnes = 4.2, avoidTolls = true),
                routeCountries = setOf("CH", "FR"),
                tolledCountries = setOf("FR"),
            )
        assertEquals(
            "Over 3.5 t: Swiss heavy vehicle charge applies · Tolls, class 3 in France",
            routeTollLine(heavyChFr, tolled),
        )

        val bike = carAvoidTolls.copy(mode = TravelMode.Bike)
        assertNull(routeTollLine(bike, tolled))
        assertNull(routeTollLine(carAvoidTolls.copy(mode = TravelMode.Walk), tolled))
    }

    @Test
    fun stepDetailTextAndStepTolledRespectVignetteStepsAndCarMode() {
        val tollStep = RouteStep("Take A1.", Turn.Merge, 1_200.0, hb, 0, toll = true)
        val shortTollStep = RouteStep("Toll booth.", Turn.Straight, 2.0, hb, 0, toll = true)
        val shortFreeStep = RouteStep("Arrive.", Turn.Arrive, 0.0, hb, 0, toll = false)
        val freeStep = RouteStep("Turn right.", Turn.Right, 52.0, hb, 0, toll = false)

        assertEquals("1.2 km · Toll", stepDetailText(tollStep, TravelMode.Car, DistanceUnit.Kilometres))
        assertEquals("0.7 mi · Toll", stepDetailText(tollStep, TravelMode.Car, DistanceUnit.MilesFeet))
        assertEquals("Toll", stepDetailText(shortTollStep, TravelMode.Car, DistanceUnit.Kilometres))
        assertNull(stepDetailText(shortFreeStep, TravelMode.Car, DistanceUnit.Kilometres))
        assertEquals("50 m", stepDetailText(freeStep, TravelMode.Car, DistanceUnit.Kilometres))
        assertEquals("1.2 km", stepDetailText(tollStep, TravelMode.Bike, DistanceUnit.Kilometres))

        val chVignetteOnly =
            Directions(
                "osm:node/1",
                kunsthaus,
                TravelMode.Car,
                hb,
                RouteStatus.Found(Route(listOf(hb, kunsthaus), 120.0, 1_500.0, steps = listOf(tollStep), hasToll = true), "s"),
                routeCountries = setOf("CH"),
                tolledCountries = setOf("CH"),
                nonVignetteTollSteps = emptySet(),
            )
        assertFalse(isStepTolled(chVignetteOnly, 0, tollStep))

        val chFrMixed =
            chVignetteOnly.copy(
                routeCountries = setOf("CH", "FR"),
                tolledCountries = setOf("CH", "FR"),
                nonVignetteTollSteps = setOf(1),
            )
        assertFalse(isStepTolled(chFrMixed, 0, tollStep))
        assertTrue(isStepTolled(chFrMixed, 1, tollStep))
    }

    @Test
    fun realBoundaryLookupCoversZurichBernViennaLinzGenevaLyonParisLyonAndAllVignetteCountries() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerTestSearchAssets()
            CountryLanguages.ensureLoaded(Dispatchers.Default)

            // 1. Zürich -> Bern (CH vignette): plain car gets vignette line and no "Toll" on steps.
            val zurich = GeoPoint(47.3769, 8.5417)
            val bern = GeoPoint(46.9480, 7.4474)
            val chRoute =
                Route(
                    points = listOf(zurich, GeoPoint(47.25, 8.0), bern),
                    seconds = 4_800.0,
                    meters = 124_800.0,
                    steps =
                        listOf(
                            RouteStep("Drive onto A1.", Turn.Depart, 2_000.0, zurich, shapeIndex = 0, toll = false),
                            RouteStep("Stay on A1.", Turn.Straight, 116_200.0, GeoPoint(47.25, 8.0), shapeIndex = 1, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, bern, shapeIndex = 2, toll = false),
                        ),
                    hasToll = true,
                )
            val chGeo = analyzeRouteTolls(chRoute, CountryLanguages::countryCodeIfLoaded)
            assertEquals(setOf("CH"), chGeo.routeCountries)
            assertEquals(setOf("CH"), chGeo.tolledCountries)
            assertEquals(emptySet(), chGeo.nonVignetteTollSteps)
            val chPlain =
                Directions(
                    "osm:node/1",
                    bern,
                    TravelMode.Car,
                    zurich,
                    RouteStatus.Found(chRoute, "s"),
                    routeCountries = chGeo.routeCountries,
                    tolledCountries = chGeo.tolledCountries,
                    nonVignetteTollSteps = chGeo.nonVignetteTollSteps,
                )
            assertEquals("Motorway vignette needed", routeTollLine(chPlain, chRoute))
            assertFalse(isStepTolled(chPlain, 1, chRoute.steps[1]))

            // 4.2 t van and 4.2 t motorhome in Switzerland both get the Swiss heavy vehicle charge only (never vignette).
            val heavyVan = VehicleProfile(kind = VehicleKind.Van, heightMeters = 2.8, weightTonnes = 4.2)
            val heavyMotorhome = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.8, weightTonnes = 4.2)
            assertEquals(
                "Over 3.5 t: Swiss heavy vehicle charge applies",
                routeTollLine(chPlain.copy(vehicle = heavyVan), chRoute),
            )
            assertEquals(
                "Over 3.5 t: Swiss heavy vehicle charge applies",
                routeTollLine(chPlain.copy(vehicle = heavyMotorhome), chRoute),
            )

            // 2. Vienna -> Linz (AT): 3.4 t gets vignette, 4.2 t gets GO-Box only (not both).
            val vienna = GeoPoint(48.1850, 16.3760)
            val linz = GeoPoint(48.2900, 14.2840)
            val atRoute =
                Route(
                    points = listOf(vienna, GeoPoint(48.20, 15.30), linz),
                    seconds = 7_200.0,
                    meters = 197_100.0,
                    steps =
                        listOf(
                            RouteStep("Drive to A1.", Turn.Depart, 2_000.0, vienna, shapeIndex = 0, toll = false),
                            RouteStep("Continue on A1.", Turn.Merge, 195_100.0, GeoPoint(48.20, 15.30), shapeIndex = 1, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, linz, shapeIndex = 2, toll = false),
                        ),
                    hasToll = true,
                )
            val atGeo = analyzeRouteTolls(atRoute, CountryLanguages::countryCodeIfLoaded)
            assertEquals(setOf("AT"), atGeo.tolledCountries)
            assertEquals(emptySet(), atGeo.nonVignetteTollSteps)
            val atDirections =
                Directions(
                    "osm:node/2",
                    linz,
                    TravelMode.Car,
                    vienna,
                    RouteStatus.Found(atRoute, "s"),
                    routeCountries = atGeo.routeCountries,
                    tolledCountries = atGeo.tolledCountries,
                    nonVignetteTollSteps = atGeo.nonVignetteTollSteps,
                )
            assertEquals(
                "Motorway vignette needed",
                routeTollLine(atDirections.copy(vehicle = VehicleProfile(kind = VehicleKind.Motorhome, weightTonnes = 3.4)), atRoute),
            )
            assertEquals(
                "Over 3.5 t: GO-Box required on Austrian motorways",
                routeTollLine(atDirections.copy(vehicle = heavyMotorhome), atRoute),
            )
            assertFalse(isStepTolled(atDirections, 1, atRoute.steps[1]))

            // 3. Geneva -> Lyon (CH motorway vignette + FR motorway toll): plain car shows "Includes tolls" and "Toll" only on FR step.
            val geneva = GeoPoint(46.2044, 6.1432)
            val chMotorway = GeoPoint(46.1700, 6.1000)
            val frA40 = GeoPoint(46.0800, 5.9500)
            val lyon = GeoPoint(45.7640, 4.8357)
            val chToFrMotorway =
                Route(
                    points = listOf(geneva, chMotorway, frA40, lyon),
                    seconds = 5_400.0,
                    meters = 157_800.0,
                    steps =
                        listOf(
                            RouteStep("Drive in Geneva.", Turn.Depart, 3_000.0, geneva, shapeIndex = 0, toll = false),
                            RouteStep("Take A1a in Switzerland.", Turn.Merge, 6_000.0, chMotorway, shapeIndex = 1, toll = true),
                            RouteStep("Take A40 toward Lyon.", Turn.Straight, 148_800.0, frA40, shapeIndex = 2, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, lyon, shapeIndex = 3, toll = false),
                        ),
                    hasToll = true,
                )
            val chFrGeo = analyzeRouteTolls(chToFrMotorway, CountryLanguages::countryCodeIfLoaded)
            assertEquals(setOf("CH", "FR"), chFrGeo.routeCountries)
            assertEquals(setOf("CH", "FR"), chFrGeo.tolledCountries)
            assertEquals(setOf(2), chFrGeo.nonVignetteTollSteps)
            val chFrPlain =
                Directions(
                    "osm:node/3",
                    lyon,
                    TravelMode.Car,
                    geneva,
                    RouteStatus.Found(chToFrMotorway, "s"),
                    routeCountries = chFrGeo.routeCountries,
                    tolledCountries = chFrGeo.tolledCountries,
                    nonVignetteTollSteps = chFrGeo.nonVignetteTollSteps,
                )
            assertEquals("Includes tolls", routeTollLine(chFrPlain, chToFrMotorway))
            assertFalse(isStepTolled(chFrPlain, 1, chToFrMotorway.steps[1]))
            assertTrue(isStepTolled(chFrPlain, 2, chToFrMotorway.steps[2]))
            assertEquals(
                "Over 3.5 t: Swiss heavy vehicle charge applies · Tolls, class 3 in France",
                routeTollLine(chFrPlain.copy(vehicle = heavyMotorhome), chToFrMotorway),
            )

            // 4. Paris -> Lyon (FR) at 2.0 m, 2.9 m, and 3.0 m (Décret art. 25.2: 3.0 m is Class 3).
            val paris = GeoPoint(48.844, 2.374)
            val frTolledRoute =
                Route(
                    points = listOf(paris, lyon),
                    seconds = 18_000.0,
                    meters = 465_000.0,
                    steps =
                        listOf(
                            RouteStep("Take A6.", Turn.Merge, 465_000.0, paris, shapeIndex = 0, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, lyon, shapeIndex = 1, toll = false),
                        ),
                    hasToll = true,
                )
            val frGeo = analyzeRouteTolls(frTolledRoute, CountryLanguages::countryCodeIfLoaded)
            assertEquals(setOf("FR"), frGeo.tolledCountries)
            assertEquals(setOf(0), frGeo.nonVignetteTollSteps)
            val frDirections =
                Directions(
                    "osm:node/4",
                    lyon,
                    TravelMode.Car,
                    paris,
                    RouteStatus.Found(frTolledRoute, "s"),
                    routeCountries = frGeo.routeCountries,
                    tolledCountries = frGeo.tolledCountries,
                    nonVignetteTollSteps = frGeo.nonVignetteTollSteps,
                )
            assertEquals("Includes tolls", routeTollLine(frDirections.copy(vehicle = VehicleProfile(heightMeters = 2.0)), frTolledRoute))
            assertEquals(
                "Tolls, class 2 in France",
                routeTollLine(frDirections.copy(vehicle = VehicleProfile(heightMeters = 2.9)), frTolledRoute),
            )
            assertEquals(
                "Tolls, class 3 in France",
                routeTollLine(frDirections.copy(vehicle = VehicleProfile(heightMeters = 3.0)), frTolledRoute),
            )
            assertTrue(isStepTolled(frDirections, 0, frTolledRoute.steps[0]))

            // 5. All remaining vignette countries resolve from bundled boundaries and emit "Motorway vignette needed" without step tags.
            for ((code, point) in listOf(
                "SI" to GeoPoint(46.0569, 14.5058),
                "CZ" to GeoPoint(50.0755, 14.4378),
                "SK" to GeoPoint(48.1486, 17.1077),
                "HU" to GeoPoint(47.4979, 19.0402),
            )) {
                val r =
                    Route(
                        points = listOf(point, GeoPoint(point.lat + 0.05, point.lon + 0.05)),
                        seconds = 900.0,
                        meters = 15_000.0,
                        steps = listOf(RouteStep("Motorway.", Turn.Straight, 15_000.0, point, shapeIndex = 0, toll = true)),
                        hasToll = true,
                    )
                val geo = analyzeRouteTolls(r, CountryLanguages::countryCodeIfLoaded)
                assertEquals(setOf(code), geo.tolledCountries)
                assertEquals(emptySet(), geo.nonVignetteTollSteps)
                val d =
                    Directions(
                        "osm:node/5",
                        r.points.last(),
                        TravelMode.Car,
                        point,
                        RouteStatus.Found(r, "s"),
                        routeCountries = geo.routeCountries,
                        tolledCountries = geo.tolledCountries,
                        nonVignetteTollSteps = geo.nonVignetteTollSteps,
                    )
                assertEquals("Motorway vignette needed", routeTollLine(d, r))
                assertFalse(isStepTolled(d, 0, r.steps[0]))
            }

            // 6. Romania's roads carry no toll flag for its vignette: a flagged span is a real toll (the Danube bridge at Giurgiu).
            val giurgiu = GeoPoint(43.8950, 25.9700)
            val bridge =
                Route(
                    points = listOf(giurgiu, GeoPoint(43.9000, 25.9650)),
                    seconds = 60.0,
                    meters = 700.0,
                    steps = listOf(RouteStep("Bridge.", Turn.Straight, 700.0, giurgiu, shapeIndex = 0, toll = true)),
                    hasToll = true,
                )
            val bridgeGeo = analyzeRouteTolls(bridge, CountryLanguages::countryCodeIfLoaded)
            assertEquals(setOf("RO"), bridgeGeo.tolledCountries)
            assertEquals(setOf(0), bridgeGeo.nonVignetteTollSteps)
        }

    @Test
    fun crossBorderTollDetectionAndVehicleRulesMatchBrennerGermanyBelgiumAndNonEurope() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerTestSearchAssets()
            CountryLanguages.ensureLoaded(Dispatchers.Default)

            val heavyMotorhome = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.9, weightTonnes = 4.0)
            // Free Brenner federal road in Austria (AT, toll=false) -> Italian A22 (IT, toll=true) does not claim GO-Box in Austria.
            val innsbruck = GeoPoint(47.2692, 11.4041)
            val vipiteno = GeoPoint(46.8900, 11.4300)
            val bolzano = GeoPoint(46.4983, 11.3548)
            val atFreeItToll =
                Route(
                    points = listOf(innsbruck, vipiteno, bolzano),
                    seconds = 6_000.0,
                    meters = 118_000.0,
                    steps =
                        listOf(
                            RouteStep("Drive B182 south.", Turn.Depart, 36_000.0, innsbruck, shapeIndex = 0, toll = false),
                            RouteStep("Take A22 toll motorway.", Turn.Merge, 82_000.0, vipiteno, shapeIndex = 1, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, bolzano, shapeIndex = 2, toll = false),
                        ),
                    hasToll = true,
                )
            val atItGeo = analyzeRouteTolls(atFreeItToll, CountryLanguages::countryCodeIfLoaded)
            assertEquals(setOf("AT", "IT"), atItGeo.routeCountries)
            assertEquals(setOf("IT"), atItGeo.tolledCountries)
            assertEquals(setOf(1), atItGeo.nonVignetteTollSteps)
            assertEquals(
                emptyList(),
                routeVehicleTollNotices(heavyMotorhome, atFreeItToll, atItGeo.routeCountries, atItGeo.tolledCountries),
            )

            // France boundaries: 2.0 m no rule, 2.4 m Class 2, 3.0 m Class 3, > 3.5 t Class 3.
            val frTolledRoute = Route(listOf(GeoPoint(48.844, 2.374), GeoPoint(45.760, 4.836)), 18_000.0, 465_000.0, hasToll = true)
            assertEquals(
                listOf("Tolls, class 2 in France"),
                routeVehicleTollNotices(VehicleProfile(heightMeters = 2.4, weightTonnes = 3.2), frTolledRoute, setOf("FR"), setOf("FR")),
            )
            assertEquals(
                listOf("Tolls, class 3 in France"),
                routeVehicleTollNotices(VehicleProfile(heightMeters = 3.0, weightTonnes = 3.5), frTolledRoute, setOf("FR"), setOf("FR")),
            )
            assertEquals(
                listOf("Tolls, class 3 in France"),
                routeVehicleTollNotices(VehicleProfile(weightTonnes = 3.6), frTolledRoute, setOf("FR"), setOf("FR")),
            )
            assertEquals(
                emptyList(),
                routeVehicleTollNotices(VehicleProfile(heightMeters = 2.0, weightTonnes = 3.5), frTolledRoute, setOf("FR"), setOf("FR")),
            )
            assertEquals(
                emptyList(),
                routeVehicleTollNotices(VehicleProfile(heightMeters = 2.6), frTolledRoute.copy(hasToll = false), setOf("FR"), emptySet()),
            )

            // Germany & Belgium: Valhalla auto ignores toll:hgv/N2/N3 (`hasToll = false`); vans > 3.5 t are warned, motorhomes are exempt.
            val deBeFreeRoute = Route(listOf(GeoPoint(50.85, 4.35), GeoPoint(50.94, 6.96)), 7_200.0, 215_000.0, hasToll = false)
            val heavyVan = VehicleProfile(kind = VehicleKind.Van, heightMeters = 2.8, weightTonnes = 4.2)
            assertEquals(
                listOf("Over 3.5 t van: German truck toll may apply", "Over 3.5 t van: Belgian truck toll may apply"),
                routeVehicleTollNotices(heavyVan, deBeFreeRoute, setOf("DE", "BE"), emptySet()),
            )
            assertEquals(emptyList(), routeVehicleTollNotices(heavyMotorhome, deBeFreeRoute, setOf("DE", "BE"), emptySet()))
            assertEquals(
                emptyList(),
                routeVehicleTollNotices(heavyVan.copy(kind = VehicleKind.Car), deBeFreeRoute, setOf("DE", "BE"), emptySet()),
            )

            // Non-European tolled cities (Tokyo, New York, Sydney, London) never trigger European rules, while Valhalla tolls still surface.
            for (cityPoint in listOf(
                GeoPoint(35.6762, 139.6503), // Tokyo
                GeoPoint(40.7580, -73.9855), // New York
                GeoPoint(-33.8688, 151.2093), // Sydney
                GeoPoint(51.4648, 0.2584), // London Dartford
            )) {
                val cityRoute =
                    Route(listOf(cityPoint, GeoPoint(cityPoint.lat + 0.02, cityPoint.lon + 0.02)), 600.0, 4_000.0, hasToll = true)
                val cityCountries = routeCountriesOf(cityRoute.points, CountryLanguages::countryCodeIfLoaded)
                assertTrue(cityCountries.isNotEmpty(), "Expected country for $cityPoint")
                assertEquals(emptyList(), routeVehicleTollNotices(heavyVan, cityRoute, cityCountries, cityCountries))
            }
        }

    @Test
    fun samplingBoundsFallbackAndDirectionsOverloadEdgeCases() {
        assertEquals(emptySet(), routeCountriesOf(emptyList()) { "CH" })
        assertEquals(setOf("CH"), routeCountriesOf(listOf(hb)) { "CH" })

        // Intermediate point >= 0.03 deg away is sampled even when endpoints match another country.
        val middleCh = GeoPoint(47.0, 8.0)
        val multi = listOf(GeoPoint(48.0, 8.0), GeoPoint(48.01, 8.01), middleCh, GeoPoint(48.5, 8.0))
        val sampled =
            routeCountriesOf(multi) { p ->
                when (p) {
                    middleCh -> "CH"
                    else -> "DE"
                }
            }
        assertEquals(setOf("DE", "CH"), sampled)

        // Summary-only tolled route (no toll steps) falls back to all route countries; out-of-bounds shapeIndex clamps safely.
        val summaryOnlyTolled = Route(listOf(hb, kunsthaus), 120.0, 1_500.0, steps = emptyList(), hasToll = true)
        assertEquals(setOf("CH"), tolledCountriesOf(summaryOnlyTolled) { "CH" })
        val outOfBoundsTollStep =
            Route(
                points = listOf(hb, kunsthaus),
                seconds = 120.0,
                meters = 1_500.0,
                steps = listOf(RouteStep("Toll", Turn.Straight, 50.0, hb, shapeIndex = 99, toll = true)),
                hasToll = true,
            )
        assertEquals(setOf("CH"), tolledCountriesOf(outOfBoundsTollStep) { "CH" })

        // routeVehicleTollNotices(directions, route) uses precomputed countries on Car routes only.
        val carDirections =
            Directions(
                placeUri = "osm:node/1",
                place = kunsthaus,
                mode = TravelMode.Car,
                position = hb,
                status = RouteStatus.Found(summaryOnlyTolled, "s"),
                vehicle = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 3.2, weightTonnes = 4.2),
                routeCountries = setOf("CH"),
                tolledCountries = setOf("CH"),
            )
        assertEquals(
            listOf("Over 3.5 t: Swiss heavy vehicle charge applies"),
            routeVehicleTollNotices(carDirections, summaryOnlyTolled),
        )
        assertEquals(emptyList(), routeVehicleTollNotices(carDirections.copy(mode = TravelMode.Bike), summaryOnlyTolled))
    }
}
