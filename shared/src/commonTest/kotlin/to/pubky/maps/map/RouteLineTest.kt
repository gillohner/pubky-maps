package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.NoRouteReason
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.buildAlternativeOptions
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The route line's draw-in, stop pin features, and what the guidance screen leaves to its banner. */
class RouteLineTest {
    private val hb = GeoPoint(47.3779, 8.5403)
    private val middle = GeoPoint(47.3740, 8.5440)
    private val middleAlt = GeoPoint(47.3710, 8.5320)
    private val kunsthaus = GeoPoint(47.3702, 8.5486)
    private val route = Route(listOf(hb, kunsthaus), 289.0, 1401.0)
    private val altRoute = Route(listOf(hb, middleAlt, kunsthaus), 649.0, 2100.0)
    private val stopRoute = Route(listOf(hb, middle, kunsthaus), 320.0, 1550.0)

    private fun directions(
        status: RouteStatus,
        request: Int = 1,
        opening: Int = 1,
    ) = Directions("osm:node/1", kunsthaus, TravelMode.Car, hb, status, request = request, opening = opening)

    @Test
    fun theLineIsCutWhereItHasDrawnToAndWholeAtTheEnd() {
        assertEquals(0.5f, routeLineStop(0.5f))
        // A gradient's step at the very start or end is not told from its neighbour.
        assertEquals(0.001f, routeLineStop(0f))
        assertEquals(0.999f, routeLineStop(0.9999f))
        // Drawn in (also at once, with animations removed): the layer's own colour, no gradient.
        assertNull(routeLineStop(1f))
        assertNull(routeLineStop(1.2f))
    }

    @Test
    fun eachOpenDirectionsSessionKeyStaysStableAcrossEditsAndReroutes() {
        val found = RouteStatus.Found(route, "s")
        val first = routeLineKey(directions(found))
        assertEquals(first, routeLineKey(directions(found)))
        // Adding stops, switching Car/Bike/Walk, swapping, or rerouting keeps the same open-route key.
        assertEquals(first, routeLineKey(directions(found, request = 2)))
        val rerouted = RouteStatus.Found(Route(listOf(hb, hb, kunsthaus), 300.0, 1500.0), "s")
        assertEquals(first, routeLineKey(directions(rerouted)))
        // Directions opened again on the same place, or for another destination, get a new key.
        assertNotEquals(first, routeLineKey(directions(found, opening = 2)))
        assertNotEquals(first, routeLineKey(directions(found).copy(placeUri = "osm:node/2")))
        // No route, no line.
        assertNull(routeLineKey(directions(RouteStatus.Finding)))
        assertNull(routeLineKey(directions(RouteStatus.Unreachable)))
    }

    @Test
    fun aLineThatHasDrawnInStandsWholeWhenTheMapComesBack() {
        val key = routeLineKey(directions(RouteStatus.Found(route, "s")))
        // Never drawn, or another opening's line was: this one draws in.
        assertEquals(false, routeLineDrawn(null, key))
        assertEquals(false, routeLineDrawn(routeLineKey(directions(RouteStatus.Found(route, "s"), opening = 2)), key))
        // Recomputing stops/mode or coming back from Settings on the same open route stands whole at once.
        assertEquals(true, routeLineDrawn(routeLineKey(directions(RouteStatus.Found(route, "s"), request = 2)), key))
        assertEquals(true, routeLineDrawn(key, key))
        // No route, no line to stand.
        assertEquals(false, routeLineDrawn(null, null))
        assertEquals(false, routeLineDrawn(key, null))
    }

    @Test
    fun routeLineStaysVisibleDuringFindingOnTheSameOpenRouteAndClearsOnFailureOrTransit() {
        val found = RouteStatus.Found(route, "s")
        val initial = routeLineDisplay(directions(found), previous = null)
        assertEquals(RouteLineDisplay("1/osm:node/1", route.points), initial)

        // Recalculating (adding/removing/reordering stops, swap, Car/Bike/Walk switch) keeps the old line on screen.
        val finding = directions(RouteStatus.Finding, request = 2).copy(stops = listOf(RouteStop("osm:node/9", middle, "Stop 1")))
        assertEquals(initial, routeLineDisplay(finding, initial))

        // Updated route replaces geometry while keeping the same key so it draws whole at once without re-animating.
        val updated = routeLineDisplay(directions(RouteStatus.Found(stopRoute, "s"), request = 2), initial)
        assertEquals(RouteLineDisplay("1/osm:node/1", stopRoute.points), updated)

        // Failed routes, Transit mode, closing, or another destination clear the kept road line.
        assertNull(routeLineDisplay(directions(RouteStatus.NoRoute(NoRouteReason.NotConnected), request = 3), updated))
        assertNull(routeLineDisplay(directions(RouteStatus.Unreachable, request = 3), updated))
        assertNull(routeLineDisplay(directions(RouteStatus.Finding, request = 3).copy(mode = TravelMode.Transit), updated))
        assertNull(routeLineDisplay(directions(RouteStatus.Finding, request = 3).copy(placeUri = "osm:node/2"), updated))
        assertNull(routeLineDisplay(null, updated))
    }

    @Test
    fun routeStopPinFeaturesCarrySequentialNumbersAndMatchTapsIncludingDuplicatePlaces() {
        val first = RouteStop("osm:node/10", middle, "Matsumotokiyoshi")
        val repeat = RouteStop("osm:node/10", kunsthaus, "Matsumotokiyoshi Branch")
        val features = routeStopPinFeatures(listOf(first, repeat), firstNumber = 2)

        assertEquals(2, features.features.size)
        val props0 = features.features[0].properties
        val props1 = features.features[1].properties
        assertEquals(first, routeStopOfPin(listOf(props0), listOf(first, repeat), firstNumber = 2))
        assertEquals(repeat, routeStopOfPin(listOf(props1), listOf(first, repeat), firstNumber = 2))
        // A stale feature from an earlier stop count is ignored instead of opening the wrong stop.
        val staleProps = routeStopPinFeatures(listOf(first), firstNumber = 1).features.first().properties
        assertNull(routeStopOfPin(listOf(staleProps), listOf(repeat), firstNumber = 1))
    }

    @Test
    fun alternativeRoutesShowInPlanningHideDuringFindingAndGuidanceAndCarryFeatureKeys() {
        val options = buildAlternativeOptions(TravelMode.Car, listOf(route, altRoute), selectedIndex = 0)
        val found = RouteStatus.Found(route, "s", routes = listOf(route, altRoute), selectedIndex = 0, alternativeOptions = options)
        val planning = routeLineDisplay(directions(found), previous = null)
        assertEquals(1, planning?.alternatives?.size)
        val altOption = planning!!.alternatives.single()
        assertEquals(1, altOption.routeIndex)
        assertEquals("+6 min", altOption.timeText)

        // While recalculating, kept geometry stays without stale alternatives.
        val finding = routeLineDisplay(directions(RouteStatus.Finding, request = 2), planning)
        assertEquals(emptyList(), finding?.alternatives)

        // During guidance, alternatives are suppressed.
        val guiding = routeLineDisplay(directions(found).copy(guiding = true), planning)
        assertEquals(emptyList(), guiding?.alternatives)

        val lineFeatures = alternativeRouteLineFeatures(listOf(altOption))
        val labelFeatures = alternativeRouteLabelFeatures(listOf(altOption))
        assertEquals(1, lineFeatures.features.size)
        assertEquals(1, labelFeatures.features.size)
        assertTrue(
            lineFeatures.features
                .single()
                .properties
                .toString()
                .contains("\"altIdx\":\"1\""),
        )
        assertTrue(
            labelFeatures.features
                .single()
                .properties
                .toString()
                .contains("\"altIdx\":\"1\""),
        )
    }
}
