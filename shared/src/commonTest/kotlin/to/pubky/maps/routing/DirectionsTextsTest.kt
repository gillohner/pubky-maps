package to.pubky.maps.routing

import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** What the route panel and the route sheet say: the ends, the summary, and one line with one action per state. */
class DirectionsTextsTest {
    private val hotel = RouteStart("osm:node/9", GeoPoint(47.3667, 8.545), "Hotel Adler")
    private val found = RouteStatus.Found(Route(emptyList(), 289.373, 1401.0), "s")

    private fun directions(
        status: RouteStatus,
        mode: TravelMode = TravelMode.Walk,
        reversed: Boolean = false,
        from: RouteStart? = null,
    ) = Directions("osm:node/1", GeoPoint(47.0, 8.0), mode, null, status, reversed = reversed, from = from)

    @Test
    fun durationsAreMinutesThenHours() {
        assertEquals("1 min", durationText(5.0))
        assertEquals("5 min", durationText(289.373))
        assertEquals("59 min", durationText(59 * 60.0))
        assertEquals("1 h", durationText(3_600.0))
        assertEquals("1 h 5 min", durationText(3_900.0))
        assertEquals("26 h 40 min", durationText(96_000.0))
    }

    @Test
    fun aRoutesTimeAndLengthHoldEachNumberToItsUnit() {
        // A wrap may fall between hours and minutes, never between a number and its unit.
        assertEquals("1\u00A0h 5\u00A0min", durationFact(3_900.0))
        assertEquals("2\u00A0h", durationFact(7_200.0))
        assertEquals("1.4\u00A0km", lengthFact(1_401.0, DistanceUnit.Kilometres))
        assertEquals("0.9\u00A0mi", lengthFact(1_401.0, DistanceUnit.MilesFeet))
    }

    @Test
    fun aFoundRouteSaysItsTimeAndLengthAndWhenItGetsThere() {
        assertEquals("5\u00A0min\u00A0· 1.4\u00A0km", routeSummaryText(found.route))
        assertEquals("Arrive at 14:32", arrivalLine("14:32"))
    }

    @Test
    fun aStepSaysWhereItIsInTheRouteAndHowFarItGoes() {
        assertEquals("Step 2 of 9\u00A0· 50\u00A0m", stepPositionText(1, 9, 52.0))
        assertEquals("Step 1 of 9\u00A0· 1.4\u00A0km", stepPositionText(0, 9, 1_401.0))
        // The end, and a step of a few metres, have no distance.
        assertEquals("Step 9 of 9", stepPositionText(8, 9, 0.0))
        assertEquals("Step 3 of 9", stepPositionText(2, 9, 4.9))
    }

    @Test
    fun thePanelNamesTheEndsInTheOrderTheRouteGoes() {
        assertEquals(RouteEnds("Your location", "Kunsthaus", placeIsTo = true), routeEnds(directions(found), "Kunsthaus"))
        // Swapped, the place is where the route starts.
        assertEquals(RouteEnds("Kunsthaus", "Your location", placeIsTo = false), routeEnds(directions(found, reversed = true), "Kunsthaus"))
        // A chosen start is named where the user's location would be.
        assertEquals(RouteEnds("Hotel Adler", "Kunsthaus", placeIsTo = true), routeEnds(directions(found, from = hotel), "Kunsthaus"))
        assertEquals(
            RouteEnds("Kunsthaus", "Hotel Adler", placeIsTo = false),
            routeEnds(directions(found, reversed = true, from = hotel), "Kunsthaus"),
        )
        // While the position is still missing, the end is named all the same.
        assertEquals("Your location", routeEnds(directions(RouteStatus.Locating), "Kunsthaus").from)
    }

    @Test
    fun theSheetIsTitledByWhichWayTheRouteGoes() {
        assertEquals("Directions to Kunsthaus", routeTitle(directions(found), "Kunsthaus"))
        assertEquals("Directions from Kunsthaus", routeTitle(directions(found, reversed = true), "Kunsthaus"))
    }

    @Test
    fun theSearchForAnEndSaysWhichEndItPicks() {
        assertEquals("Choose start", chooseEndText(start = true))
        assertEquals("Choose destination", chooseEndText(start = false))
    }

    @Test
    fun aFoundRouteAndOneBeingAskedForHaveNoNotice() {
        assertNull(routeNotice(directions(found)))
        // Grey bars stand for the route's time while it is asked for.
        assertNull(routeNotice(directions(RouteStatus.Finding)))
    }

    @Test
    fun eachStateWithoutARouteIsOneLineWithAtMostOneAction() {
        fun notice(status: RouteStatus) = routeNotice(directions(status))
        assertEquals(RouteNotice("Finding your location…"), notice(RouteStatus.Locating))
        assertEquals(
            RouteNotice("Location access is off", RouteAction.OpenLocationAccess),
            notice(RouteStatus.NoLocation(NoLocationReason.AccessOff)),
        )
        assertEquals(
            RouteNotice("Location access is needed", RouteAction.AskLocationAccess),
            notice(RouteStatus.NoLocation(NoLocationReason.AccessNotAllowed)),
        )
        assertEquals(
            RouteNotice("Location is off", RouteAction.TurnOnLocation),
            notice(RouteStatus.NoLocation(NoLocationReason.LocationOff)),
        )
        assertEquals(
            RouteNotice("Only approximate location is allowed", RouteAction.OpenLocationAccess),
            notice(RouteStatus.NoLocation(NoLocationReason.Approximate)),
        )
        assertEquals(RouteNotice("No location yet", RouteAction.TryAgain), notice(RouteStatus.NoLocation(NoLocationReason.NoFix)))
        assertEquals(RouteNotice("Too far for a route on foot"), notice(RouteStatus.NoRoute(NoRouteReason.TooFar)))
        assertEquals(RouteNotice("No road or path near one of the ends"), notice(RouteStatus.NoRoute(NoRouteReason.NoRoadNear)))
        assertEquals(RouteNotice("No route on foot between these places"), notice(RouteStatus.NoRoute(NoRouteReason.NotConnected)))
        assertEquals(RouteNotice("Can't reach routing", RouteAction.TryAgain), notice(RouteStatus.Unreachable))
    }

    @Test
    fun everyNoticeFitsOneLineOfAPhone() {
        // 412 dp less the sheet's margins holds about 40 characters of body text.
        val statuses =
            listOf(RouteStatus.Locating, RouteStatus.Unreachable) +
                NoLocationReason.entries.map { RouteStatus.NoLocation(it) } +
                NoRouteReason.entries.map { RouteStatus.NoRoute(it) }
        for (status in statuses) {
            for (mode in TravelMode.entries) {
                val text = routeNotice(directions(status, mode), offlineMode = true)!!.text
                assertTrue(text.length <= 40, "$text is ${text.length} characters")
                assertTrue('\n' !in text && !text.endsWith('.'), text)
            }
        }
        val vehicleRefusal =
            routeNotice(
                Directions(
                    "osm:node/1",
                    GeoPoint(47.0, 8.0),
                    TravelMode.Car,
                    null,
                    RouteStatus.NoRoute(NoRouteReason.NotConnected),
                    vehicle = VehicleProfile(heightMeters = 3.2),
                ),
            )!!.text
        assertTrue(vehicleRefusal.length <= 40, "$vehicleRefusal is ${vehicleRefusal.length} characters")
        assertTrue('\n' !in vehicleRefusal && !vehicleRefusal.endsWith('.'), vehicleRefusal)
    }

    @Test
    fun aNoticeNamesTheModeNotTheServer() {
        assertEquals(
            "Too far for a route by bike",
            routeNotice(directions(RouteStatus.NoRoute(NoRouteReason.TooFar), TravelMode.Bike))?.text,
        )
        assertEquals(
            "No route by car between these places",
            routeNotice(directions(RouteStatus.NoRoute(NoRouteReason.NotConnected), TravelMode.Car))?.text,
        )
    }

    @Test
    fun fourReasonsForAMissingPositionAreFourLines() {
        val texts = NoLocationReason.entries.map { routeNotice(directions(RouteStatus.NoLocation(it)))?.text }
        assertEquals(NoLocationReason.entries.size, texts.toSet().size)
    }

    @Test
    fun anActionThePhoneCannotTakeIsNotOffered() {
        // No way to open the app's settings: the line stands alone.
        assertEquals(
            RouteNotice("Location access is off"),
            routeNotice(directions(RouteStatus.NoLocation(NoLocationReason.AccessOff)), canOpenSettings = false),
        )
        // No way to open the phone's location setting: Try again asks for the position.
        assertEquals(
            RouteNotice("Location is off", RouteAction.TryAgain),
            routeNotice(directions(RouteStatus.NoLocation(NoLocationReason.LocationOff)), canTurnOnLocation = false),
        )
    }

    @Test
    fun inOfflineModeARouteNoServerWasAskedForNeedsAConnection() {
        assertEquals(
            RouteNotice("Routes need a connection", RouteAction.TurnOffOfflineMode),
            routeNotice(directions(RouteStatus.Unreachable), offlineMode = true),
        )
        // Everything else says what it says online: a missing position is missing either way.
        assertEquals(
            RouteNotice("Location is off", RouteAction.TurnOnLocation),
            routeNotice(directions(RouteStatus.NoLocation(NoLocationReason.LocationOff)), offlineMode = true),
        )
        assertNull(routeNotice(directions(found), offlineMode = true))
    }

    @Test
    fun theActionsAreNamedByWhatTheyDo() {
        assertEquals("Allow location", RouteAction.OpenLocationAccess.label)
        assertEquals("Allow location", RouteAction.AskLocationAccess.label)
        assertEquals("Turn on location", RouteAction.TurnOnLocation.label)
        assertEquals("Try again", RouteAction.TryAgain.label)
        assertEquals("Turn off Offline mode", RouteAction.TurnOffOfflineMode.label)
    }

    @Test
    fun theTabsAreCarBikeWalkAndTransit() {
        assertEquals(listOf("Car", "Bike", "Walk", "Transit"), TravelMode.entries.map { it.label })
        assertEquals(
            RouteNotice("No transit trips found"),
            routeNotice(directions(RouteStatus.NoRoute(NoRouteReason.NoTransitTrips), TravelMode.Transit)),
        )
        assertEquals(
            RouteNotice("Transit needs a connection", RouteAction.TurnOffOfflineMode),
            routeNotice(directions(RouteStatus.Unreachable, TravelMode.Transit), offlineMode = true),
        )
    }

    @Test
    fun stopArrivalAndLegTextFormatsWithAndWithoutArrival() {
        val leg = RouteLeg(seconds = 300.0, meters = 1400.0, stepRange = 0 until 2)
        assertEquals("5\u00A0min\u00A0· 1.4\u00A0km", legSummaryText(leg))
        assertEquals("Arrive at 14:15\u00A0· 5\u00A0min\u00A0· 1.4\u00A0km", stopArrivalAndLegText(leg, "14:15"))
        assertEquals("5\u00A0min\u00A0· 1.4\u00A0km", stopArrivalAndLegText(leg, null))
    }

    @Test
    fun vehicleSummaryAndLimitRefusalNoticeRespectActiveUnits() {
        assertNull(routeVehicleSummary(null))
        assertNull(routeVehicleSummary(VehicleProfile.Default))

        val tall = VehicleProfile(heightMeters = 3.2)
        assertEquals("Checked for 3.2 m", routeVehicleSummary(tall, DistanceUnit.Kilometres))
        assertEquals("Checked for 10.5 ft", routeVehicleSummary(tall, DistanceUnit.MilesFeet))
        // Never print a smaller size than the checked value (3.45 m is 11.32 ft -> 11.4 ft; 3.44 t keeps two decimals; 3.4 t -> 3.8 tons).
        assertEquals("Checked for 11.4 ft", routeVehicleSummary(VehicleProfile(heightMeters = 3.45), DistanceUnit.MilesFeet))
        assertEquals("Checked for 11.4 ft", routeVehicleSummary(VehicleProfile(heightMeters = 3.45), DistanceUnit.MilesYards))
        assertEquals("Checked for 3.44 t", routeVehicleSummary(VehicleProfile(weightTonnes = 3.44), DistanceUnit.Kilometres))
        assertEquals("Checked for 3.8 tons", routeVehicleSummary(VehicleProfile(weightTonnes = 3.4), DistanceUnit.MilesFeet))
        val maxSizes =
            VehicleProfile(
                heightMeters = 10.0,
                widthMeters = 5.0,
                lengthMeters = 30.0,
                weightTonnes = 100.0,
            )
        assertEquals(
            "Checked for 32.8 ft\u00A0· 16.4 ft wide\u00A0· 98.4 ft long\u00A0· 110.2 tons",
            routeVehicleSummary(maxSizes, DistanceUnit.MilesFeet),
        )

        val full =
            VehicleProfile(
                heightMeters = 3.2,
                widthMeters = 2.3,
                lengthMeters = 7.4,
                weightTonnes = 3.5,
                avoidTolls = true,
                avoidFerries = true,
            )
        assertEquals(
            "Checked for 3.2 m\u00A0· 2.3 m wide\u00A0· 7.4 m long\u00A0· 3.5 t\u00A0· avoids tolls and ferries",
            routeVehicleSummary(full, DistanceUnit.Kilometres),
        )
        assertEquals("Avoids tolls and ferries", routeVehicleSummary(VehicleProfile(avoidTolls = true, avoidFerries = true)))

        assertEquals(
            RouteNotice("No car route within your vehicle limits"),
            routeNotice(
                Directions(
                    "osm:node/1",
                    GeoPoint(47.0, 8.0),
                    TravelMode.Car,
                    null,
                    RouteStatus.NoRoute(NoRouteReason.NotConnected),
                    vehicle = tall,
                ),
            ),
        )
        // Bike and avoid-only car routes keep the generic not-connected message.
        assertEquals(
            RouteNotice("No route by car between these places"),
            routeNotice(
                Directions(
                    "osm:node/1",
                    GeoPoint(47.0, 8.0),
                    TravelMode.Car,
                    null,
                    RouteStatus.NoRoute(NoRouteReason.NotConnected),
                    vehicle = VehicleProfile(avoidTolls = true),
                ),
            ),
        )
    }

    @Test
    fun avoidCostLineUsesDisplayedMinuteDifferenceAndOmitsZeroOrGuided() {
        val lyonRoute = Route(listOf(GeoPoint(45.76, 4.83), GeoPoint(43.61, 3.87)), seconds = 21_486.0, meters = 426_000.0)
        val lucerneRoute = Route(listOf(GeoPoint(47.05, 8.31), GeoPoint(46.17, 8.80)), seconds = 16_373.0, meters = 190_300.0)

        fun carDirections(
            route: Route,
            vehicle: VehicleProfile?,
            baselineSeconds: Double?,
            mode: TravelMode = TravelMode.Car,
            guiding: Boolean = false,
        ) = Directions(
            "osm:node/1",
            route.points.last(),
            mode,
            route.points.first(),
            RouteStatus.Found(route, "https://valhalla1.openstreetmap.de"),
            guiding = guiding,
            vehicle = vehicle,
            avoidBaselineSeconds = baselineSeconds,
        )

        // Displayed minute difference (358 min - 205 min = 153 min = +2 h 33 min), avoiding raw-delta rounding drift.
        assertEquals(
            "+2 h 33 min without tolls",
            routeAvoidCostLine(carDirections(lyonRoute, VehicleProfile(avoidTolls = true), baselineSeconds = 12_276.0), lyonRoute),
        )
        assertEquals(
            "+2 h 27 min without motorways",
            routeAvoidCostLine(
                carDirections(lucerneRoute, VehicleProfile(avoidMotorways = true), baselineSeconds = 7_539.0),
                lucerneRoute,
            ),
        )
        assertEquals(
            "+19 min without tolls or motorways",
            routeAvoidCostLine(
                carDirections(
                    lyonRoute.copy(seconds = 3_826.0),
                    VehicleProfile(avoidTolls = true, avoidMotorways = true),
                    baselineSeconds = 2_698.0,
                ),
                lyonRoute.copy(seconds = 3_826.0),
            ),
        )
        assertEquals(
            "+21 min without tolls, ferries or motorways",
            routeAvoidCostLine(
                carDirections(
                    lyonRoute.copy(seconds = 4_174.0),
                    VehicleProfile(avoidTolls = true, avoidFerries = true, avoidMotorways = true),
                    baselineSeconds = 2_910.0,
                ),
                lyonRoute.copy(seconds = 4_174.0),
            ),
        )

        // Sub-minute / equal / faster / non-finite baselines, guiding, non-Car, or missing avoids return null.
        assertNull(
            routeAvoidCostLine(
                carDirections(lyonRoute.copy(seconds = 851.0), VehicleProfile(avoidTolls = true), baselineSeconds = 851.0),
                lyonRoute.copy(seconds = 851.0),
            ),
        )
        assertNull(
            routeAvoidCostLine(
                carDirections(lyonRoute.copy(seconds = 855.0), VehicleProfile(avoidTolls = true), baselineSeconds = 845.0),
                lyonRoute.copy(seconds = 855.0),
            ),
        )
        assertNull(
            routeAvoidCostLine(
                carDirections(lyonRoute.copy(seconds = 855.0), VehicleProfile(avoidTolls = true), baselineSeconds = 1_000.0),
                lyonRoute.copy(seconds = 855.0),
            ),
        )
        assertNull(
            routeAvoidCostLine(
                carDirections(lyonRoute, VehicleProfile(avoidTolls = true), baselineSeconds = Double.NaN),
                lyonRoute,
            ),
        )
        assertNull(
            routeAvoidCostLine(
                carDirections(lyonRoute, VehicleProfile(avoidTolls = true), baselineSeconds = 12_276.0, guiding = true),
                lyonRoute,
            ),
        )
        assertNull(
            routeAvoidCostLine(
                carDirections(lyonRoute, VehicleProfile(avoidTolls = true), baselineSeconds = 12_276.0, mode = TravelMode.Bike),
                lyonRoute,
            ),
        )
        assertNull(
            routeAvoidCostLine(
                carDirections(lyonRoute, VehicleProfile(heightMeters = 3.2), baselineSeconds = 12_276.0),
                lyonRoute,
            ),
        )
        assertNull(
            routeAvoidCostLine(
                carDirections(lyonRoute, VehicleProfile(avoidTolls = true), baselineSeconds = null),
                lyonRoute,
            ),
        )

        // Summary drops redundant avoids when cost line is displayed while preserving vehicle limits.
        assertNull(routeVehicleSummary(VehicleProfile(avoidTolls = true), includeAvoids = false))
        assertEquals(
            "Checked for 3.2 m",
            routeVehicleSummary(VehicleProfile(heightMeters = 3.2, avoidTolls = true), includeAvoids = false),
        )
    }

    @Test
    fun avoidCostLineIsHiddenWhileTracePendingOrWhenAvoidedRoadRemainsOnRoute() {
        val baseRoute = Route(listOf(GeoPoint(45.76, 4.83), GeoPoint(43.61, 3.87)), seconds = 21_486.0, meters = 426_000.0)

        fun carDirections(
            route: Route,
            vehicle: VehicleProfile,
            tollsPending: Boolean = false,
            tolledCountries: Set<String> = emptySet(),
        ) = Directions(
            placeUri = "osm:node/1",
            place = route.points.last(),
            mode = TravelMode.Car,
            position = route.points.first(),
            status = RouteStatus.Found(route, "https://valhalla1.openstreetmap.de"),
            vehicle = vehicle,
            tollsPending = tollsPending,
            tolledCountries = tolledCountries,
            avoidBaselineSeconds = 12_276.0,
        )

        val tolledRoute = baseRoute.copy(hasToll = true)
        assertNull(routeAvoidCostLine(carDirections(tolledRoute, VehicleProfile(avoidTolls = true)), tolledRoute))
        assertNull(
            routeAvoidCostLine(
                carDirections(tolledRoute, VehicleProfile(avoidTolls = true, avoidMotorways = true)),
                tolledRoute,
            ),
        )
        assertNull(
            routeAvoidCostLine(
                carDirections(baseRoute, VehicleProfile(avoidTolls = true), tolledCountries = setOf("CH")),
                baseRoute,
            ),
        )
        assertNull(routeAvoidCostLine(carDirections(baseRoute, VehicleProfile(avoidTolls = true), tollsPending = true), baseRoute))

        val ferryStep = RouteStep("Board ferry", Turn.Ferry, 1_000.0, baseRoute.points.first())
        val ferryStepRoute = baseRoute.copy(steps = listOf(ferryStep))
        assertNull(routeAvoidCostLine(carDirections(ferryStepRoute, VehicleProfile(avoidFerries = true)), ferryStepRoute))

        val ferryFlagRoute = baseRoute.copy(hasFerry = true)
        assertNull(routeAvoidCostLine(carDirections(ferryFlagRoute, VehicleProfile(avoidFerries = true)), ferryFlagRoute))

        val highwayRoute = baseRoute.copy(hasHighway = true)
        assertNull(routeAvoidCostLine(carDirections(highwayRoute, VehicleProfile(avoidMotorways = true)), highwayRoute))
        assertNull(
            routeAvoidCostLine(
                carDirections(highwayRoute, VehicleProfile(avoidTolls = true, avoidMotorways = true)),
                highwayRoute,
            ),
        )
    }
}
