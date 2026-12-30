package to.pubky.maps.routing

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.METERS_PER_MILE
import to.pubky.maps.config.VehicleKind
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.Fixtures
import kotlin.math.round
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull

class ValhallaTest {
    @Test
    fun aRouteAnswerGivesItsLineTimeAndLength() {
        // FOSSGIS' answer by car from Zürich HB to the Kunsthaus (2026-11-26).
        val route = parseValhallaRoute(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"))
        assertEquals(94, route.points.size)
        assertEquals(GeoPoint(47.378186, 8.540583), route.points.first())
        assertEquals(GeoPoint(47.370255, 8.548698), route.points.last())
        assertEquals(289.373, route.seconds, 0.001)
        assertEquals(1401.0, route.meters, 0.001)
    }

    @Test
    fun aRouteAnswerGivesItsStepsInOrder() {
        // The same answer, asked with turn instructions in English.
        val route = parseValhallaRoute(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json"))
        // Each where its maneuver begins on the line (its begin_shape_index).
        val index = listOf(0, 7, 12, 13, 36, 56, 65, 85, 93)
        val at = index.map { route.points[it] }
        assertEquals(
            listOf(
                RouteStep("Drive north.", Turn.Depart, 35.0, at[0], index[0]),
                RouteStep("Turn right onto Museumstrasse.", Turn.Right, 52.0, at[1], index[1]),
                RouteStep("Bear right onto Bahnhofquai.", Turn.SlightRight, 30.0, at[2], index[2]),
                RouteStep("Keep left to stay on Bahnhofquai.", Turn.KeepLeft, 406.0, at[3], index[3]),
                RouteStep("Turn left onto Rudolf-Brun-Brücke.", Turn.Left, 329.0, at[4], index[4]),
                RouteStep("Turn right onto Seilergraben.", Turn.Right, 205.0, at[5], index[5]),
                RouteStep("Bear right onto Hirschengraben.", Turn.SlightRight, 262.0, at[6], index[6]),
                RouteStep("Bear right onto Heimplatz.", Turn.SlightRight, 81.0, at[7], index[7]),
                RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, at[8], index[8]),
            ),
            route.steps.map { it.copy(meters = round(it.meters), seconds = 0.0, spoken = null) },
        )
        assertEquals(route.points.last(), route.steps.last().at)
    }

    @Test
    fun aStepKeepsItsTimeAndWhatToSayAloud() {
        val steps = parseValhallaRoute(Fixtures.read("hauptbahnhof-kunsthaus.valhalla.json")).steps
        assertEquals(listOf(18.0, 11.4, 5.8, 77.2, 70.7, 40.7, 50.0, 15.5, 0.0), steps.map { round(it.seconds * 10) / 10 })
        // Valhalla's verbal instructions: the depart step has no alert, the arrival nothing after it.
        assertEquals(
            SpokenStep(null, "Drive north. Then, in 40 meters, Turn right onto Museumstrasse.", "Continue for 40 meters."),
            steps[0].spoken,
        )
        assertEquals(
            SpokenStep(
                "Turn right onto Museumstrasse.",
                "Turn right onto Museumstrasse. Then Bear right onto Bahnhofquai.",
                "Continue for 50 meters.",
            ),
            steps[1].spoken,
        )
        assertEquals(SpokenStep("Your destination will be on the right.", "Your destination is on the right.", null), steps.last().spoken)
    }

    @Test
    fun aStepWithNothingToSayHasNoSpokenSentences() {
        val json =
            """{"trip":{"legs":[{"shape":"${encode(GeoPoint(1.0, 2.0), GeoPoint(1.5, 2.5))}","maneuvers":[""" +
                """{"type":1,"instruction":"Walk east.","length":0.5,"verbal_pre_transition_instruction":" "},""" +
                """{"type":6,"instruction":"You have arrived.","begin_shape_index":1,""" +
                """"verbal_post_transition_instruction":" Done. "}]}],""" +
                """"summary":{"time":60,"length":0.5}}}"""
        val steps = parseValhallaRoute(json).steps
        assertNull(steps[0].spoken)
        assertEquals(SpokenStep(null, null, "Done."), steps[1].spoken)
    }

    @Test
    fun stepsOfEveryLegFollowEachOtherAndOnesWithoutASentenceAreLeftOut() {
        val json =
            """{"trip":{"legs":[{"shape":"${encode(GeoPoint(1.0, 2.0), GeoPoint(1.5, 2.5))}","maneuvers":[""" +
                """{"type":1,"instruction":"Walk east.","length":0.5},""" +
                """{"type":99,"instruction":"Take the gondola.","length":1.2,"begin_shape_index":1},""" +
                """{"type":15,"instruction":" ","length":0.1}]},""" +
                """{"shape":"${encode(
                    GeoPoint(1.5, 2.5),
                    GeoPoint(2.0, 3.0),
                )}","maneuvers":[{"type":6,"instruction":"You have arrived.","begin_shape_index":1}]}],""" +
                """"summary":{"time":60,"length":2.5}}}"""
        // A step's index is into its own leg's line; its place in the route's line counts the legs before.
        assertEquals(
            listOf(
                RouteStep("Walk east.", Turn.Depart, 500.0, GeoPoint(1.0, 2.0), 0),
                RouteStep("Take the gondola.", Turn.Straight, 1200.0, GeoPoint(1.5, 2.5), 1),
                RouteStep("You have arrived.", Turn.Arrive, 0.0, GeoPoint(2.0, 3.0), 2),
            ),
            parseValhallaRoute(json).steps,
        )
    }

    @Test
    fun aStepPastItsLegsLineIsAtTheLinesEnd() {
        val json =
            """{"trip":{"legs":[{"shape":"${encode(GeoPoint(1.0, 2.0), GeoPoint(1.5, 2.5))}","maneuvers":[""" +
                """{"type":4,"instruction":"You have arrived.","begin_shape_index":7}]}],"summary":{"time":60,"length":2.5}}}"""
        val step = parseValhallaRoute(json).steps.single()
        assertEquals(GeoPoint(1.5, 2.5), step.at)
        assertEquals(1, step.shapeIndex)
    }

    @Test
    fun maneuverTypesGiveTheStepsIcons() {
        val turns = (0..43).associateWith(::valhallaTurn)
        assertEquals(Turn.Depart, turns[2])
        assertEquals(Turn.Arrive, turns[5])
        assertEquals(Turn.SharpRight, turns[11])
        assertEquals(Turn.UTurnLeft, turns[13])
        assertEquals(Turn.SharpLeft, turns[14])
        assertEquals(Turn.SlightLeft, turns[16])
        assertEquals(Turn.Straight, turns[17])
        assertEquals(Turn.KeepRight, turns[20])
        assertEquals(Turn.KeepLeft, turns[19])
        assertEquals(Turn.Merge, turns[38])
        assertEquals(Turn.Roundabout, turns[26])
        assertEquals(Turn.Ferry, turns[28])
        assertEquals(Turn.Straight, turns[8])
        // Every kind of step has a type that gives it.
        assertEquals(Turn.entries.toSet(), turns.values.toSet())
    }

    @Test
    fun legsAreJoinedWithoutRepeatingTheirSharedPoint() {
        // Two legs: (1,2) -> (1.5,2.5) and (1.5,2.5) -> (2,3).
        val json =
            """{"trip":{"legs":[{"shape":"${encode(GeoPoint(1.0, 2.0), GeoPoint(1.5, 2.5))}"},""" +
                """{"shape":"${encode(GeoPoint(1.5, 2.5), GeoPoint(2.0, 3.0))}"}],"summary":{"time":60,"length":2.5}}}"""
        val route = parseValhallaRoute(json)
        assertEquals(listOf(GeoPoint(1.0, 2.0), GeoPoint(1.5, 2.5), GeoPoint(2.0, 3.0)), route.points)
        assertEquals(2500.0, route.meters, 0.001)
    }

    @Test
    fun anAnswerWithoutALineIsNotARoute() {
        assertFailsWith<IllegalArgumentException> { parseValhallaRoute("""{"trip":{"legs":[],"summary":{"time":0,"length":0}}}""") }
    }

    @Test
    fun polylineDecodesNegativeCoordinatesAndStopsAtATruncatedPoint() {
        val encoded = encode(GeoPoint(-33.868820, 151.209296), GeoPoint(40.712776, -74.005974))
        assertEquals(listOf(GeoPoint(-33.86882, 151.209296), GeoPoint(40.712776, -74.005974)), decodePolyline6(encoded))
        assertEquals(listOf(GeoPoint(-33.86882, 151.209296)), decodePolyline6(encoded.dropLast(1)))
        assertEquals(emptyList(), decodePolyline6(""))
    }

    @Test
    fun theRequestAsksForTheLineAndEnglishStepsByTheModesCosting() {
        val body = Json.parseToJsonElement(valhallaRouteBody(GeoPoint(47.0, 8.0), GeoPoint(47.5, 8.5), TravelMode.Bike)).jsonObject
        assertEquals("bicycle", body["costing"]!!.jsonPrimitive.content)
        assertEquals("instructions", body["directions_type"]!!.jsonPrimitive.content)
        assertEquals("en-US", body["language"]!!.jsonPrimitive.content)
        assertEquals("polyline6", body["shape_format"]!!.jsonPrimitive.content)
        val locations = body["locations"]!!.jsonArray.map { it.jsonObject }
        assertEquals(listOf(47.0, 47.5), locations.map { it["lat"]!!.jsonPrimitive.double })
        assertEquals(listOf(8.0, 8.5), locations.map { it["lon"]!!.jsonPrimitive.double })
        assertEquals(listOf("break", "break"), locations.map { it["type"]!!.jsonPrimitive.content })
        assertEquals(
            listOf("auto", "bicycle", "pedestrian"),
            listOf(TravelMode.Car, TravelMode.Bike, TravelMode.Walk).map { it.costing },
        )
    }

    @Test
    fun multiStopRequestSendsBreakLocationsAndParsesPerLegSummaries() {
        val stop = GeoPoint(47.3722, 8.5446)
        val body =
            Json
                .parseToJsonElement(
                    valhallaRouteBody(listOf(GeoPoint(47.3779, 8.5403), stop, GeoPoint(47.3702, 8.5486)), TravelMode.Car),
                ).jsonObject
        val locations = body["locations"]!!.jsonArray.map { it.jsonObject }
        assertEquals(3, locations.size)
        assertEquals(listOf("break", "break", "break"), locations.map { it["type"]!!.jsonPrimitive.content })

        val leg0Shape = encode(GeoPoint(47.3779, 8.5403), stop)
        val leg1Shape = encode(stop, GeoPoint(47.3702, 8.5486))
        val json =
            """{"trip":{"legs":[""" +
                """{"shape":"$leg0Shape","summary":{"time":180.0,"length":0.9},"maneuvers":[""" +
                """{"type":1,"instruction":"Drive south.","length":0.9,"time":180.0,"begin_shape_index":0},""" +
                """{"type":5,"instruction":"You have arrived at stop 1.","length":0.0,"time":0.0,"begin_shape_index":1}]},""" +
                """{"shape":"$leg1Shape","summary":{"time":120.0,"length":0.6},"maneuvers":[""" +
                """{"type":1,"instruction":"Continue east.","length":0.6,"time":120.0,"begin_shape_index":0},""" +
                """{"type":4,"instruction":"You have arrived.","length":0.0,"time":0.0,"begin_shape_index":1}]}],""" +
                """"summary":{"time":300.0,"length":1.5}}}"""
        val route = parseValhallaRoute(json)
        assertEquals(3, route.points.size)
        assertEquals(300.0, route.seconds, 0.001)
        assertEquals(1500.0, route.meters, 0.001)
        assertEquals(
            listOf(
                RouteLeg(seconds = 180.0, meters = 900.0, stepRange = 0 until 2, endPointIndex = 1),
                RouteLeg(seconds = 120.0, meters = 600.0, stepRange = 2 until 4, endPointIndex = 2),
            ),
            route.legs,
        )
        assertEquals("Drive south.", route.steps[route.legs[0].stepRange.first].instruction)
        assertEquals("Continue east.", route.steps[route.legs[1].stepRange.first].instruction)
    }

    @Test
    fun milesRequestSendsMilesUnitsAndScalesReturnedMilesToMeters() {
        val body =
            Json
                .parseToJsonElement(
                    valhallaRouteBody(GeoPoint(40.758, -73.985), GeoPoint(40.761, -73.978), TravelMode.Car, DistanceUnit.MilesFeet),
                ).jsonObject
        assertEquals("miles", body["units"]!!.jsonPrimitive.content)

        val shape = encode(GeoPoint(40.758, -73.985), GeoPoint(40.761, -73.978))
        val jsonWithUnits =
            """{"trip":{"units":"miles","legs":[{"shape":"$shape","summary":{"time":120.0,"length":1.0},""" +
                """"maneuvers":[{"type":1,"instruction":"Drive north.","length":1.0,"time":120.0,"begin_shape_index":0},""" +
                """{"type":4,"instruction":"You have arrived.","length":0.0,"time":0.0,"begin_shape_index":1}]}],""" +
                """"summary":{"time":120.0,"length":1.0}}}"""
        val route = parseValhallaRoute(jsonWithUnits)
        assertEquals(METERS_PER_MILE, route.meters, 0.001)
        assertEquals(METERS_PER_MILE, route.legs.single().meters, 0.001)
        assertEquals(METERS_PER_MILE, route.steps.first().meters, 0.001)

        val jsonWithoutUnits =
            """{"trip":{"legs":[{"shape":"$shape","maneuvers":[""" +
                """{"type":1,"instruction":"Drive north.","length":0.5,"time":60.0,"begin_shape_index":0}]}],""" +
                """"summary":{"time":60.0,"length":0.5}}}"""
        val fallbackRoute = parseValhallaRoute(jsonWithoutUnits, DistanceUnit.MilesYards)
        assertEquals(0.5 * METERS_PER_MILE, fallbackRoute.meters, 0.001)
        assertEquals(0.5 * METERS_PER_MILE, fallbackRoute.steps.single().meters, 0.001)

        // Real Valhalla /route responses place "units" on the root object; prefer it over the
        // requested fallback if a server ignores `"units": "miles"` and answers in kilometers.
        val jsonWithRootKm =
            """{"units":"kilometers","trip":{"legs":[{"shape":"$shape","summary":{"time":120.0,"length":2.0},""" +
                """"maneuvers":[{"type":1,"instruction":"Drive north.","length":2.0,"time":120.0,"begin_shape_index":0}]}],""" +
                """"summary":{"time":120.0,"length":2.0}}}"""
        val rootKmRoute = parseValhallaRoute(jsonWithRootKm, DistanceUnit.MilesFeet)
        assertEquals(2_000.0, rootKmRoute.meters, 0.001)
        assertEquals(2_000.0, rootKmRoute.legs.single().meters, 0.001)
        assertEquals(2_000.0, rootKmRoute.steps.single().meters, 0.001)
    }

    @Test
    fun optimizedRouteReadsOriginalIndexAndRoute() {
        val shape = encode(GeoPoint(1.0, 2.0), GeoPoint(1.5, 2.5), GeoPoint(2.0, 3.0))
        val json =
            """{"trip":{"locations":[{"original_index":0},{"original_index":2},{"original_index":1},{"original_index":3}],""" +
                """"legs":[{"shape":"$shape","summary":{"time":120.0,"length":2.0}}],""" +
                """"summary":{"time":120.0,"length":2.0}}}"""
        val optimized = parseValhallaOptimizedRoute(json)
        assertEquals(listOf(0, 2, 1, 3), optimized.originalIndices)
        assertEquals(120.0, optimized.route.seconds, 0.001)
        assertEquals(2_000.0, optimized.route.meters, 0.001)
    }

    @Test
    fun extractIntermediateOrderFallsBackToIdentityOnInvalidIndices() {
        assertEquals(listOf(0, 1), extractIntermediateOrder(listOf(0, 1, 2), totalPoints = 4, stopCount = 2))
        assertEquals(listOf(0, 1), extractIntermediateOrder(listOf(1, 0, 2, 3), totalPoints = 4, stopCount = 2))
        assertEquals(listOf(0, 1), extractIntermediateOrder(listOf(0, 1, 1, 3), totalPoints = 4, stopCount = 2))
        assertEquals(listOf(1, 0), extractIntermediateOrder(listOf(0, 2, 1, 3), totalPoints = 4, stopCount = 2))
    }

    @Test
    fun errorCodesSayWhyThereIsNoRoute() {
        // FOSSGIS' answer to a 4,000 km walk.
        val tooFar = """{"error_code":154,"error":"Path distance exceeds the max distance limit: 100000 meters","status_code":400}"""
        assertEquals(154, valhallaErrorCode(tooFar))
        assertNull(valhallaErrorCode("<html>Bad Request</html>"))
        assertEquals(NoRouteReason.TooFar, noRouteReason(150))
        assertEquals(NoRouteReason.TooFar, noRouteReason(154))
        assertEquals(NoRouteReason.TooFar, noRouteReason(158))
        assertEquals(NoRouteReason.NoRoadNear, noRouteReason(171))
        assertEquals(NoRouteReason.NoRoadNear, noRouteReason(172))
        assertEquals(NoRouteReason.NotConnected, noRouteReason(170))
        assertEquals(NoRouteReason.NotConnected, noRouteReason(442))
        assertEquals(NoRouteReason.NotConnected, noRouteReason(199))
        assertNull(noRouteReason(100))
        assertNull(noRouteReason(110))
        assertNull(noRouteReason(149))
        assertNull(noRouteReason(160))
        assertNull(noRouteReason(200))
        assertNull(noRouteReason(400))
        assertNull(noRouteReason(420))
        assertNull(noRouteReason(424))
        assertNull(noRouteReason(500))
    }

    @Test
    fun carRouteAndMatrixBodiesIncludeVehicleLimitsAndAvoidsAndOtherModesOmitThem() {
        val motorhome =
            VehicleProfile(
                kind = VehicleKind.Motorhome,
                heightMeters = 3.2,
                widthMeters = 2.3,
                lengthMeters = 7.4,
                weightTonnes = 3.5,
                avoidTolls = true,
                avoidFerries = true,
                avoidMotorways = true,
            )
        val carBody =
            Json
                .parseToJsonElement(
                    valhallaRouteBody(
                        listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.55)),
                        TravelMode.Car,
                        DistanceUnit.Kilometres,
                        motorhome,
                    ),
                ).jsonObject
        val autoOptions = carBody["costing_options"]!!.jsonObject["auto"]!!.jsonObject
        assertEquals(3.2, autoOptions["height"]!!.jsonPrimitive.double, 0.001)
        assertEquals(2.3, autoOptions["width"]!!.jsonPrimitive.double, 0.001)
        assertEquals(7.4, autoOptions["length"]!!.jsonPrimitive.double, 0.001)
        assertEquals(3.5, autoOptions["weight"]!!.jsonPrimitive.double, 0.001)
        assertEquals(0.0, autoOptions["use_tolls"]!!.jsonPrimitive.double, 0.001)
        assertEquals(0.0, autoOptions["use_ferry"]!!.jsonPrimitive.double, 0.001)
        assertEquals(0.0, autoOptions["use_highways"]!!.jsonPrimitive.double, 0.001)

        // Default car profile emits no costing_options block at all.
        val defaultCarBody =
            Json
                .parseToJsonElement(
                    valhallaRouteBody(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.55), TravelMode.Car),
                ).jsonObject
        assertNull(defaultCarBody["costing_options"])

        // Bike and Walk never send car dimensions or car avoid toggles.
        for (mode in listOf(TravelMode.Bike, TravelMode.Walk)) {
            val nonCarBody =
                Json
                    .parseToJsonElement(
                        valhallaRouteBody(
                            listOf(GeoPoint(47.37, 8.54), GeoPoint(47.38, 8.55)),
                            mode,
                            DistanceUnit.Kilometres,
                            motorhome,
                        ),
                    ).jsonObject
            assertNull(nonCarBody["costing_options"])
        }

        // Time/distance matrix shares the same vehicle costing_options for car routes.
        val matrixCar =
            Json
                .parseToJsonElement(
                    valhallaMatrixBody(
                        listOf(GeoPoint(47.37, 8.54)),
                        listOf(GeoPoint(47.38, 8.55)),
                        TravelMode.Car,
                        motorhome,
                    ),
                ).jsonObject
        val matrixAuto = matrixCar["costing_options"]!!.jsonObject["auto"]!!.jsonObject
        assertEquals(3.2, matrixAuto["height"]!!.jsonPrimitive.double, 0.001)
        assertEquals(0.0, matrixAuto["use_ferry"]!!.jsonPrimitive.double, 0.001)
    }

    @Test
    fun routeParsesHasTollOnTripLegAndSteps() {
        val leg0Shape = encode(GeoPoint(47.3779, 8.5403), GeoPoint(47.3748, 8.5435))
        val leg1Shape = encode(GeoPoint(47.3748, 8.5435), GeoPoint(47.3702, 8.5486))
        val json =
            """{"trip":{"legs":[""" +
                """{"shape":"$leg0Shape","summary":{"time":120.0,"length":0.8,"has_toll":false},"maneuvers":[""" +
                """{"type":1,"instruction":"Drive south.","length":0.8,"time":120.0,"begin_shape_index":0}]},""" +
                """{"shape":"$leg1Shape","summary":{"time":180.0,"length":1.2,"has_toll":true},"maneuvers":[""" +
                """{"type":10,"instruction":"Take toll motorway.","length":1.2,"time":180.0,"begin_shape_index":0,"toll":true},""" +
                """{"type":4,"instruction":"Arrive.","length":0.0,"time":0.0,"begin_shape_index":1}]}],""" +
                """"summary":{"time":300.0,"length":2.0,"has_toll":true}}}"""
        val route = parseValhallaRoute(json)
        assertEquals(true, route.hasToll)
        assertEquals(listOf(false, true), route.legs.map { it.hasToll })
        assertEquals(listOf(false, true, false), route.steps.map { it.toll })

        // Summary-only toll flag (such as an urban toll gantry node with untagged maneuvers) sets route.hasToll.
        val gantryJson =
            """{"trip":{"legs":[{"shape":"$leg0Shape","maneuvers":[""" +
                """{"type":1,"instruction":"Drive north.","length":0.8,"time":60.0,"begin_shape_index":0}]}],""" +
                """"summary":{"time":60.0,"length":0.8,"has_toll":true}}}"""
        val gantryRoute = parseValhallaRoute(gantryJson)
        assertEquals(true, gantryRoute.hasToll)
        assertEquals(listOf(false), gantryRoute.steps.map { it.toll })

        // Leg summary omitting/false has_toll still records leg.hasToll = true when a maneuver carries toll = true.
        val legMixedJson =
            """{"trip":{"legs":[{"shape":"$leg0Shape","summary":{"time":120.0,"length":0.8,"has_toll":false},"maneuvers":[""" +
                """{"type":1,"instruction":"Take toll ramp.","length":0.8,"time":120.0,"begin_shape_index":0,"toll":true}]}],""" +
                """"summary":{"time":120.0,"length":0.8,"has_toll":false}}}"""
        val legMixedRoute = parseValhallaRoute(legMixedJson)
        assertEquals(true, legMixedRoute.hasToll)
        assertEquals(listOf(true), legMixedRoute.legs.map { it.hasToll })
    }

    @Test
    fun routeParsesHasHighwayAndHasFerryFromSummaryAndSteps() {
        val leg0Shape = encode(GeoPoint(47.3779, 8.5403), GeoPoint(47.3748, 8.5435))
        val leg1Shape = encode(GeoPoint(47.3748, 8.5435), GeoPoint(47.3702, 8.5486))
        val summaryFlagsJson =
            """{"trip":{"legs":[""" +
                """{"shape":"$leg0Shape","summary":{"time":120.0,"length":0.8,"has_highway":true},"maneuvers":[""" +
                """{"type":1,"instruction":"Merge onto motorway.","length":0.8,"time":120.0,"begin_shape_index":0}]},""" +
                """{"shape":"$leg1Shape","summary":{"time":180.0,"length":1.2,"has_ferry":true},"maneuvers":[""" +
                """{"type":4,"instruction":"Arrive.","length":0.0,"time":0.0,"begin_shape_index":1}]}],""" +
                """"summary":{"time":300.0,"length":2.0,"has_highway":false,"has_ferry":false}}}"""
        val summaryFlagsRoute = parseValhallaRoute(summaryFlagsJson)
        assertEquals(true, summaryFlagsRoute.hasHighway)
        assertEquals(true, summaryFlagsRoute.hasFerry)

        val ferryManeuverJson =
            """{"trip":{"legs":[{"shape":"$leg0Shape","maneuvers":[""" +
                """{"type":28,"instruction":"Take ferry.","length":0.8,"time":120.0,"begin_shape_index":0}]}],""" +
                """"summary":{"time":120.0,"length":0.8,"has_highway":true}}}"""
        val ferryManeuverRoute = parseValhallaRoute(ferryManeuverJson)
        assertEquals(true, ferryManeuverRoute.hasHighway)
        assertEquals(true, ferryManeuverRoute.hasFerry)
    }

    @Test
    fun traceAttributesBodyRequestsEdgeWalkKilometersAndRequiredFilters() {
        val body = Json.parseToJsonElement(valhallaTraceAttributesBody("abc~def")).jsonObject
        assertEquals("abc~def", body["encoded_polyline"]!!.jsonPrimitive.content)
        assertEquals("auto", body["costing"]!!.jsonPrimitive.content)
        assertEquals("edge_walk", body["shape_match"]!!.jsonPrimitive.content)
        assertEquals("kilometers", body["units"]!!.jsonPrimitive.content)
        val filters = body["filters"]!!.jsonObject
        assertEquals("include", filters["action"]!!.jsonPrimitive.content)
        val attributes = filters["attributes"]!!.jsonArray.map { it.jsonPrimitive.content }.toSet()
        assertEquals(
            setOf(
                "edge.toll",
                "edge.tunnel",
                "edge.length",
                "edge.speed",
                "edge.begin_shape_index",
                "edge.end_shape_index",
                "edge.end_node.admin_index",
                "node.admin_index",
                "admin.country_code",
            ),
            attributes,
        )

        val bikeBody = Json.parseToJsonElement(valhallaTraceAttributesBody("abc~def", TravelMode.Bike)).jsonObject
        assertEquals("bicycle", bikeBody["costing"]!!.jsonPrimitive.content)
        assertEquals("edge_walk", bikeBody["shape_match"]!!.jsonPrimitive.content)
        assertEquals(
            setOf("edge.tunnel", "edge.length", "edge.speed", "edge.begin_shape_index", "edge.end_shape_index"),
            bikeBody["filters"]!!
                .jsonObject["attributes"]!!
                .jsonArray
                .map { it.jsonPrimitive.content }
                .toSet(),
        )

        val walkBody = Json.parseToJsonElement(valhallaTraceAttributesBody("abc~def", TravelMode.Walk)).jsonObject
        assertEquals("pedestrian", walkBody["costing"]!!.jsonPrimitive.content)
        assertEquals("walk_or_snap", walkBody["shape_match"]!!.jsonPrimitive.content)
        assertEquals(
            setOf("edge.tunnel", "edge.length", "edge.speed", "edge.begin_shape_index", "edge.end_shape_index", "shape"),
            walkBody["filters"]!!
                .jsonObject["attributes"]!!
                .jsonArray
                .map { it.jsonPrimitive.content }
                .toSet(),
        )
    }

    @Test
    fun parseValhallaTraceAttributesReadsCountriesTollLengthsAndUnits() {
        val json =
            """{"units":"kilometers","admins":[{"country_code":" de "},{"country_code":"CH"},{}],""" +
                """"edges":[{"toll":true,"length":1.25,"begin_shape_index":0,"end_shape_index":3,"end_node":{"admin_index":0}},""" +
                """{"toll":false,"length":0.8,"begin_shape_index":3,"end_shape_index":5,"end_node":{"admin_index":1}},""" +
                """{"toll":true,"length":0.4,"begin_shape_index":5,"end_shape_index":6,"end_node":{"admin_index":99}}]}"""
        val parsed = parseValhallaTraceAttributes(json)
        assertEquals(
            listOf(
                ValhallaTraceEdge(toll = true, lengthKm = 1.25, beginShapeIndex = 0, endShapeIndex = 3, countryCode = "DE"),
                ValhallaTraceEdge(toll = false, lengthKm = 0.8, beginShapeIndex = 3, endShapeIndex = 5, countryCode = "CH"),
                ValhallaTraceEdge(toll = true, lengthKm = 0.4, beginShapeIndex = 5, endShapeIndex = 6, countryCode = null),
            ),
            parsed.edges,
        )

        val milesJson =
            """{"units":"miles","admins":[{"country_code":"fr"}],""" +
                """"edges":[{"toll":true,"length":2.0,"begin_shape_index":0,"end_shape_index":2,"end_node":{"admin_index":0}}]}"""
        val milesParsed = parseValhallaTraceAttributes(milesJson)
        assertEquals(2.0 * METERS_PER_MILE / 1_000.0, milesParsed.edges.single().lengthKm, 1e-6)

        assertFailsWith<IllegalArgumentException> {
            parseValhallaTraceAttributes("""{"units":"kilometers","admins":[]}""")
        }
    }

    @Test
    fun encodePolyline6RoundTripsWithDecodePolyline6() {
        val points =
            listOf(
                GeoPoint(47.378186, 8.540583),
                GeoPoint(47.370255, 8.548698),
                GeoPoint(-34.603722, -58.381592),
                GeoPoint(51.500729, -0.124625),
            )
        val decoded = decodePolyline6(encodePolyline6(points))
        assertEquals(points.size, decoded.size)
        for (i in points.indices) {
            assertEquals(points[i].lat, decoded[i].lat, 1e-6)
            assertEquals(points[i].lon, decoded[i].lon, 1e-6)
        }
    }

    private fun encode(vararg points: GeoPoint): String {
        val out = StringBuilder()
        var lastLat = 0L
        var lastLon = 0L

        fun put(value: Long) {
            var v = if (value < 0) (value shl 1).inv() else value shl 1
            while (v >= 0x20) {
                out.append(((0x20 or (v and 0x1f).toInt()) + 63).toChar())
                v = v shr 5
            }
            out.append((v.toInt() + 63).toChar())
        }
        for (p in points) {
            val lat = kotlin.math.round(p.lat * 1e6).toLong()
            val lon = kotlin.math.round(p.lon * 1e6).toLong()
            put(lat - lastLat)
            put(lon - lastLon)
            lastLat = lat
            lastLon = lon
        }
        // A backslash in the line would need escaping in JSON; these test points have none.
        return out.toString()
    }

    @Test
    fun aLongRealRouteAcrossCountriesDecodesUnchanged() {
        // Real FOSSGIS car route Hamburg -> Nice (1,423.22 km across 6 countries, 21,949 points).
        val route = parseValhallaRoute(Fixtures.read("hamburg-nice.valhalla.json"))
        assertEquals(21_949, route.points.size)
        assertEquals(GeoPoint(53.551114, 9.993674), route.points.first())
        assertEquals(GeoPoint(43.710229, 7.261986), route.points.last())
        assertEquals(1_423_220.0, route.meters, 1.0)
        assertEquals(44, route.steps.size)
        assertEquals("Drive northeast on Plan.", route.steps.first().instruction)
        assertEquals("You have arrived at your destination.", route.steps.last().instruction)
    }

    @Test
    fun polylineCapsDecodedPointsAndRejectsOverlongVarintsAndBadCharacters() {
        assertEquals(500_000, decodePolyline6("??".repeat(500_000)).size)
        // 13th chunk at shift 60 with payload <= 0x0f fits in 64 bits (Max/Min Long); 0x10 or continuation fails.
        assertEquals(listOf(GeoPoint(90.0, 0.0)), decodePolyline6("}" + "~".repeat(11) + "N?"))
        assertEquals(listOf(GeoPoint(-90.0, 0.0)), decodePolyline6("~".repeat(12) + "N?"))
        assertFailsWith<IllegalArgumentException> {
            decodePolyline6("~".repeat(12) + "O?")
        }
        assertFailsWith<IllegalArgumentException> {
            decodePolyline6("??".repeat(500_001))
        }
        assertFailsWith<IllegalArgumentException> {
            decodePolyline6("~".repeat(20) + "?")
        }
        assertFailsWith<IllegalArgumentException> {
            decodePolyline6("abc!def")
        }
    }

    @Test
    fun multiLegValhallaRouteCountsPointsAcrossAllLegsTogether() {
        val atLimit =
            """{"trip":{"legs":[{"shape":"${"??".repeat(
                250_000,
            )}"},{"shape":"${"??".repeat(250_000)}"}],"summary":{"time":60,"length":1}}}"""
        assertEquals(499_999, parseValhallaRoute(atLimit).points.size)

        // Two legs each under 500,000 on their own exceed 500,000 together.
        val overLimit =
            """{"trip":{"legs":[{"shape":"${"??".repeat(
                300_000,
            )}"},{"shape":"${"??".repeat(200_001)}"}],"summary":{"time":60,"length":1}}}"""
        assertFailsWith<IllegalArgumentException> {
            parseValhallaRoute(overLimit)
        }
        assertFailsWith<IllegalArgumentException> {
            parseValhallaOptimizedRoute(overLimit)
        }
    }

    @Test
    fun routeBodyIncludesAlternatesOnlyForTwoPointRoadRoutes() {
        val withAlternates =
            Json
                .parseToJsonElement(
                    valhallaRouteBody(
                        listOf(GeoPoint(52.52, 13.405), GeoPoint(52.39, 13.064)),
                        TravelMode.Walk,
                        alternates = 2,
                    ),
                ).jsonObject
        assertEquals(2, withAlternates["alternates"]!!.jsonPrimitive.content.toInt())

        val withStop =
            Json
                .parseToJsonElement(
                    valhallaRouteBody(
                        listOf(GeoPoint(52.52, 13.405), GeoPoint(52.45, 13.20), GeoPoint(52.39, 13.064)),
                        TravelMode.Car,
                        alternates = 2,
                    ),
                ).jsonObject
        assertNull(withStop["alternates"])
    }

    @Test
    fun routeWithAlternativesSharesPolylinePointBudgetAcrossPrimaryAndAlternates() {
        val mainShape = encode(GeoPoint(52.52, 13.405), GeoPoint(52.49, 13.24), GeoPoint(52.39, 13.064))
        val altShape = encode(GeoPoint(52.52, 13.405), GeoPoint(52.41, 13.26), GeoPoint(52.39, 13.064))
        val json =
            """{"trip":{"legs":[{"shape":"$mainShape","summary":{"time":2700.0,"length":35.1,"has_highway":true}}],""" +
                """"summary":{"time":2700.0,"length":35.1,"has_highway":true}},""" +
                """"alternates":[{"trip":{"legs":[{"shape":"$altShape","summary":{"time":3420.0,"length":40.3,"has_highway":false}}],""" +
                """"summary":{"time":3420.0,"length":40.3,"has_highway":false}}}]}"""
        val parsed = parseValhallaRouteWithAlternatives(json)
        assertEquals(true, parsed.route.hasHighway)
        assertEquals(true, parsed.route.hasHighwayKnown)
        assertEquals(1, parsed.alternatives.size)
        assertEquals(false, parsed.alternatives.single().hasHighway)
        assertEquals(true, parsed.alternatives.single().hasHighwayKnown)

        // 3 points in primary + 3 points in alternate = 6 total; cap 5 must reject the combined response.
        assertFailsWith<IllegalArgumentException> {
            parseValhallaRouteWithAlternatives(json, maxPoints = 5)
        }
    }

    @Test
    fun routeWithAlternativesSkipsNullMissingTripAndOnePointAlternatesWithoutDroppingPrimary() {
        val mainShape = encode(GeoPoint(52.52, 13.405), GeoPoint(52.49, 13.24), GeoPoint(52.39, 13.064))
        val onePointShape = encode(GeoPoint(52.52, 13.405))
        val goodAltShape = encode(GeoPoint(52.52, 13.405), GeoPoint(52.41, 13.26), GeoPoint(52.39, 13.064))

        val nullAlternatesJson =
            """{"trip":{"legs":[{"shape":"$mainShape","summary":{"time":2700.0,"length":35.1}}],""" +
                """"summary":{"time":2700.0,"length":35.1}},"alternates":null}"""
        val parsedNull = parseValhallaRouteWithAlternatives(nullAlternatesJson)
        assertEquals(3, parsedNull.route.points.size)
        assertEquals(emptyList(), parsedNull.alternatives)

        val brokenEntriesJson =
            """{"trip":{"legs":[{"shape":"$mainShape","summary":{"time":2700.0,"length":35.1}}],""" +
                """"summary":{"time":2700.0,"length":35.1}},"alternates":[""" +
                """null,""" +
                """{"units":"kilometers"},""" +
                """{"trip":null},""" +
                """{"trip":{"legs":[{"shape":"$onePointShape","summary":{"time":100.0,"length":0.1}}],""" +
                """"summary":{"time":100.0,"length":0.1}}},""" +
                """{"trip":{"legs":[{"shape":"$goodAltShape","summary":{"time":3420.0,"length":40.3}}],""" +
                """"summary":{"time":3420.0,"length":40.3}}}]}"""
        val parsedBroken = parseValhallaRouteWithAlternatives(brokenEntriesJson)
        assertEquals(3, parsedBroken.route.points.size)
        assertEquals(1, parsedBroken.alternatives.size)
        assertEquals(3420.0, parsedBroken.alternatives.single().seconds, 0.001)

        // Point budget overflow inside an alternate must still fail instead of being swallowed.
        assertFailsWith<IllegalArgumentException> {
            parseValhallaRouteWithAlternatives(brokenEntriesJson, maxPoints = 5)
        }
    }

    @Test
    fun routeWaypointsBodyMarksThroughPointsAndDisablesAlternates() {
        val waypoints =
            listOf(
                RouteWaypoint(GeoPoint(52.52, 13.405)),
                RouteWaypoint(GeoPoint(52.45, 13.20), through = true),
                RouteWaypoint(GeoPoint(52.39, 13.064)),
            )
        val obj =
            Json
                .parseToJsonElement(
                    valhallaRouteWaypointsBody(waypoints, TravelMode.Bike, alternates = 2),
                ).jsonObject
        val locations = obj["locations"]!!.jsonArray
        assertEquals(3, locations.size)
        assertEquals("break", locations[0].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("through", locations[1].jsonObject["type"]!!.jsonPrimitive.content)
        assertEquals("break", locations[2].jsonObject["type"]!!.jsonPrimitive.content)
        // Valhalla ignores alternates cleanly; we omit alternates whenever `through` points exist.
        assertNull(obj["alternates"])
    }
}
