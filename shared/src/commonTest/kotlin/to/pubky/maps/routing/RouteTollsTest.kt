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
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteTollsTest {
    private val hb = GeoPoint(47.3779, 8.5403)
    private val kunsthaus = GeoPoint(47.3702, 8.5486)

    @Test
    fun routeTollNoticeDistinguishesIncludedVsUnavoidedAndHidesNonCar() {
        val tolled = Route(listOf(hb, kunsthaus), 120.0, 1_500.0, hasToll = true)
        val free = Route(listOf(hb, kunsthaus), 120.0, 1_500.0, hasToll = false)

        val carDefault = Directions("osm:node/1", kunsthaus, TravelMode.Car, hb, RouteStatus.Found(tolled, "s"))
        assertEquals(RouteTollNotice("Includes tolls", unavoided = false), routeTollNotice(carDefault, tolled))
        assertNull(routeTollNotice(carDefault.copy(status = RouteStatus.Found(free, "s")), free))

        val carAvoidTolls = carDefault.copy(vehicle = VehicleProfile(avoidTolls = true))
        assertEquals(RouteTollNotice("Tolls on route — could not avoid", unavoided = true), routeTollNotice(carAvoidTolls, tolled))

        val bike = carAvoidTolls.copy(mode = TravelMode.Bike)
        assertNull(routeTollNotice(bike, tolled))
        assertNull(routeTollNotice(carAvoidTolls.copy(mode = TravelMode.Walk), tolled))
    }

    @Test
    fun stepDetailTextFormatsDistanceAndTollForCarOnly() {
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
    }

    @Test
    fun crossBorderTollDetectionSeparatesTollFreeAndTolledCountriesWithRealBoundaries() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerTestSearchAssets()
            CountryLanguages.ensureLoaded(Dispatchers.Default)

            // Cross-border Geneva (CH, local toll-free streets) -> Lyon (FR, tolled autoroute).
            val geneva = GeoPoint(46.2044, 6.1432)
            val border = GeoPoint(46.1100, 6.0800)
            val lyon = GeoPoint(45.7640, 4.8357)
            val chToFr =
                Route(
                    points = listOf(geneva, border, lyon),
                    seconds = 5_400.0,
                    meters = 148_000.0,
                    steps =
                        listOf(
                            RouteStep("Drive south in Geneva.", Turn.Depart, 5_000.0, geneva, shapeIndex = 0, toll = false),
                            RouteStep("Take A40 toward Lyon.", Turn.Merge, 143_000.0, border, shapeIndex = 1, toll = true),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, lyon, shapeIndex = 2, toll = false),
                        ),
                    hasToll = true,
                )
            val all = routeCountriesOf(chToFr.points, CountryLanguages::countryCodeIfLoaded)
            val tolled = tolledCountriesOf(chToFr, CountryLanguages::countryCodeIfLoaded)
            assertEquals(setOf("CH", "FR"), all)
            assertEquals(setOf("FR"), tolled)

            // Heavy motorhome (> 3.5 t, 2.8 m tall): Swiss PSVA (all roads) + French Class 3 (> 3.5 t).
            val heavyMotorhome = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.8, weightTonnes = 4.2)
            assertEquals(
                listOf(
                    "Over 3.5 t: Swiss PSVA applies on all roads",
                    "France Class 3 tall/heavy toll rates apply",
                ),
                routeVehicleTollNotices(heavyMotorhome, chToFr, all, tolled),
            )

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
            val atItAll = routeCountriesOf(atFreeItToll.points, CountryLanguages::countryCodeIfLoaded)
            val atItTolled = tolledCountriesOf(atFreeItToll, CountryLanguages::countryCodeIfLoaded)
            assertEquals(setOf("AT", "IT"), atItAll)
            assertEquals(setOf("IT"), atItTolled)
            assertEquals(emptyList(), routeVehicleTollNotices(heavyMotorhome, atFreeItToll, atItAll, atItTolled))
        }

    @Test
    fun countryRulesHandleAustriaFranceClassesGermanyBelgiumVanVsMotorhomeAndNonEurope() =
        runTest {
            CountryLanguages.clearLoadedForTest()
            registerTestSearchAssets()
            CountryLanguages.ensureLoaded(Dispatchers.Default)

            val atTolledRoute = Route(listOf(GeoPoint(48.185, 16.376), GeoPoint(48.290, 14.284)), 7_200.0, 185_000.0, hasToll = true)
            val atFreeRoute = atTolledRoute.copy(hasToll = false)
            val heavyMotorhome = VehicleProfile(kind = VehicleKind.Motorhome, heightMeters = 2.9, weightTonnes = 4.0)
            assertEquals(
                listOf("Over 3.5 t: GO-Box required on Austrian motorways"),
                routeVehicleTollNotices(heavyMotorhome, atTolledRoute, setOf("AT"), setOf("AT")),
            )
            assertEquals(emptyList(), routeVehicleTollNotices(heavyMotorhome, atFreeRoute, setOf("AT"), emptySet()))

            // France: Class 2 (2.0 < height <= 3.0 and <= 3.5 t), Class 3 (> 3.0 m or > 3.5 t), none when <= 2.0 m & <= 3.5 t or toll-free.
            val frTolledRoute = Route(listOf(GeoPoint(48.844, 2.374), GeoPoint(45.760, 4.836)), 18_000.0, 465_000.0, hasToll = true)
            assertEquals(
                listOf("France Class 2 tall-vehicle toll rates apply"),
                routeVehicleTollNotices(VehicleProfile(heightMeters = 2.4, weightTonnes = 3.2), frTolledRoute, setOf("FR"), setOf("FR")),
            )
            assertEquals(
                listOf("France Class 3 tall/heavy toll rates apply"),
                routeVehicleTollNotices(VehicleProfile(heightMeters = 3.2, weightTonnes = 3.4), frTolledRoute, setOf("FR"), setOf("FR")),
            )
            assertEquals(
                listOf("France Class 3 tall/heavy toll rates apply"),
                routeVehicleTollNotices(VehicleProfile(weightTonnes = 3.6), frTolledRoute, setOf("FR"), setOf("FR")),
            )
            assertEquals(
                emptyList(),
                routeVehicleTollNotices(VehicleProfile(heightMeters = 2.0, weightTonnes = 3.5), frTolledRoute, setOf("FR"), setOf("FR")),
            )
            assertEquals(
                listOf("France Class 2 tall-vehicle toll rates apply"),
                routeVehicleTollNotices(VehicleProfile(heightMeters = 3.0, weightTonnes = 3.5), frTolledRoute, setOf("FR"), setOf("FR")),
            )
            assertEquals(
                emptyList(),
                routeVehicleTollNotices(VehicleProfile(heightMeters = 1.9, weightTonnes = 2.2), frTolledRoute, setOf("FR"), setOf("FR")),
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
        assertEquals(listOf("Over 3.5 t: Swiss PSVA applies on all roads"), routeVehicleTollNotices(carDirections, summaryOnlyTolled))
        assertEquals(emptyList(), routeVehicleTollNotices(carDirections.copy(mode = TravelMode.Bike), summaryOnlyTolled))
    }
}
