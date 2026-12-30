package to.pubky.maps.map

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.dp
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteThroughPoint
import to.pubky.maps.routing.TravelMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteDragTest {
    @Test
    fun hitAreaHonors24DpBoundaryAndPrefersExistingDotsOverLine() {
        val start = GeoPoint(0.0, 0.0)
        val end = GeoPoint(0.0, 1.0)
        val through = listOf(RouteThroughPoint(GeoPoint(0.0, 0.5), legIndex = 0))
        val project: (GeoPoint) -> DpOffset = { pt -> DpOffset((pt.lon * 200.0).dp, 100.dp) }

        // 23.5 dp perpendicular to horizontal line at x=40, y=100 -> inside 24 dp hit corridor.
        val insideLine =
            hitTestRouteForDrag(
                tapDp = DpOffset(40.dp, 123.5.dp),
                routePoints = listOf(start, end),
                throughPoints = through,
                project = project,
            )
        assertIs<RouteDragHit.Line>(insideLine)

        // 24.5 dp perpendicular -> outside 24 dp corridor.
        val outsideLine =
            hitTestRouteForDrag(
                tapDp = DpOffset(40.dp, 124.5.dp),
                routePoints = listOf(start, end),
                throughPoints = through,
                project = project,
            )
        assertNull(outsideLine)

        // Within 24 dp of an existing through dot (x=100, y=100) wins over hitting the line.
        val hitDot =
            hitTestRouteForDrag(
                tapDp = DpOffset(100.dp, 123.5.dp),
                routePoints = listOf(start, end),
                throughPoints = through,
                project = project,
            )
        assertEquals(0, assertIs<RouteDragHit.ThroughDot>(hitDot).index)

        // 24.5 dp from dot center misses the dot and line.
        assertNull(
            hitTestRouteForDrag(
                tapDp = DpOffset(100.dp, 124.5.dp),
                routePoints = listOf(start, end),
                throughPoints = through,
                project = project,
            ),
        )
    }

    @Test
    fun dateLineSegmentInterpolatesShortestArcAcrossAntimeridian() {
        val west = GeoPoint(-16.80, 179.95)
        val east = GeoPoint(-16.70, -179.95)
        val hit =
            hitTestRouteForDrag(
                tapDp = DpOffset(150.dp, 100.dp),
                routePoints = listOf(west, east),
                throughPoints = emptyList(),
                project = { pt ->
                    if (pt == west) DpOffset(100.dp, 100.dp) else DpOffset(200.dp, 100.dp)
                },
            )
        val lineHit = assertIs<RouteDragHit.Line>(hit)
        assertEquals(-16.75, lineHit.point.lat, 1e-6)
        // Must cross near 180 / -180 rather than jumping through longitude 0.0.
        assertTrue(kotlin.math.abs(lineHit.point.lon) >= 179.99, "expected near antimeridian, got ${lineHit.point.lon}")
    }

    @Test
    fun visibleThroughPointsHideDraggedDotPassedDotsAndTransitRoutes() {
        val p0 = GeoPoint(47.376, 8.541)
        val p1 = GeoPoint(47.374, 8.544)
        val p2 = GeoPoint(47.372, 8.547)
        val through = listOf(RouteThroughPoint(p0, 0), RouteThroughPoint(p1, 0), RouteThroughPoint(p2, 0))
        val found = RouteStatus.Found(Route(listOf(p0, p1, p2), 120.0, 600.0), "https://v.test")
        val base = Directions("u", p2, TravelMode.Car, p0, found, throughPoints = through)

        assertEquals(listOf(p0, p1, p2), visibleThroughPoints(base, editingIndex = null))
        assertEquals(listOf(p0, p2), visibleThroughPoints(base, editingIndex = 1))
        assertEquals(listOf(p1, p2), visibleThroughPoints(base.copy(guiding = true, passedThrough = 1), editingIndex = null))
        assertEquals(emptyList(), visibleThroughPoints(base.copy(mode = TravelMode.Transit), editingIndex = null))
    }
}
