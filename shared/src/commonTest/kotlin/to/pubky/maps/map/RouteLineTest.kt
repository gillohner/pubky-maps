package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals
import kotlin.test.assertNull

/** The route line's draw-in, and what the guidance screen leaves to its banner. */
class RouteLineTest {
    private val hb = GeoPoint(47.3779, 8.5403)
    private val kunsthaus = GeoPoint(47.3702, 8.5486)
    private val route = Route(listOf(hb, kunsthaus), 289.0, 1401.0)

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
    fun eachRequestAndEachNewRouteWhileGuidingDrawsItsLineOnce() {
        val found = RouteStatus.Found(route, "s")
        val first = routeLineKey(directions(found))
        assertEquals(first, routeLineKey(directions(found)))
        // Another mode, a swap, Try again: another request.
        assertNotEquals(first, routeLineKey(directions(found, request = 2)))
        // Directions opened again on the same place.
        assertNotEquals(first, routeLineKey(directions(found, opening = 2)))
        // A new route found while this one guides keeps the request: its line tells them apart.
        val rerouted = RouteStatus.Found(Route(listOf(hb, hb, kunsthaus), 300.0, 1500.0), "s")
        assertNotEquals(first, routeLineKey(directions(rerouted)))
        // No route, no line.
        assertNull(routeLineKey(directions(RouteStatus.Finding)))
        assertNull(routeLineKey(directions(RouteStatus.Unreachable)))
    }

    @Test
    fun aLineThatHasDrawnInStandsWholeWhenTheMapComesBack() {
        val key = routeLineKey(directions(RouteStatus.Found(route, "s")))
        // Never drawn, or another route's line was: this one draws in.
        assertEquals(false, routeLineDrawn(null, key))
        assertEquals(false, routeLineDrawn(routeLineKey(directions(RouteStatus.Found(route, "s"), request = 2)), key))
        // The same route after Settings or a turned phone (the key is kept with the screen's state).
        assertEquals(true, routeLineDrawn(key, key))
        // No route, no line to stand.
        assertEquals(false, routeLineDrawn(null, null))
        assertEquals(false, routeLineDrawn(key, null))
    }

    @Test
    fun guidanceLeavesAFailedRouteToItsBanner() {
        assertEquals(emptySet(), missingWhileGuiding(setOf(ServicePart.Routing)))
        assertEquals(
            setOf(ServicePart.Homeserver, ServicePart.Search),
            missingWhileGuiding(setOf(ServicePart.Homeserver, ServicePart.Routing, ServicePart.Search)),
        )
        assertEquals(emptySet(), missingWhileGuiding(emptySet()))
    }
}
