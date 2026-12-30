package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteTunnelsTest {
    @Test
    fun extractRouteTunnelsMergesTinyTagSplitsKeepsRealGapsAndReadsEdgeSpeeds() {
        // Straight north route with points ~100 m apart (0.0009 deg lat ~= 100.08 m).
        val points = List(12) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) }
        val along = cumulativeMeters(points)
        val route = Route(points = points, seconds = 60.0, meters = along.last())

        val edges =
            listOf(
                ValhallaTraceEdge(
                    toll = false,
                    lengthKm = 0.2,
                    beginShapeIndex = 0,
                    endShapeIndex = 2,
                    countryCode = "CH",
                    tunnel = false,
                    speedKmh = 90.0,
                ),
                // Tunnel 1: 2..5 (with a 0 m split at 3 -> 4, plus speed change 90 -> 60 km/h)
                ValhallaTraceEdge(
                    toll = false,
                    lengthKm = 0.1,
                    beginShapeIndex = 2,
                    endShapeIndex = 3,
                    countryCode = "CH",
                    tunnel = true,
                    speedKmh = 90.0,
                ),
                ValhallaTraceEdge(
                    toll = false,
                    lengthKm = 0.2,
                    beginShapeIndex = 3,
                    endShapeIndex = 5,
                    countryCode = "CH",
                    tunnel = true,
                    speedKmh = 60.0,
                ),
                // Real open-air gap 5..7 (~200 m -> must stay separate!)
                ValhallaTraceEdge(
                    toll = false,
                    lengthKm = 0.2,
                    beginShapeIndex = 5,
                    endShapeIndex = 7,
                    countryCode = "CH",
                    tunnel = false,
                    speedKmh = 80.0,
                ),
                // Tunnel 2: 7..10
                ValhallaTraceEdge(
                    toll = false,
                    lengthKm = 0.3,
                    beginShapeIndex = 7,
                    endShapeIndex = 10,
                    countryCode = "CH",
                    tunnel = true,
                    speedKmh = 80.0,
                ),
                ValhallaTraceEdge(
                    toll = false,
                    lengthKm = 0.1,
                    beginShapeIndex = 10,
                    endShapeIndex = 11,
                    countryCode = "CH",
                    tunnel = false,
                    speedKmh = 80.0,
                ),
            )

        val tunnels = extractRouteTunnels(route, edges)
        assertEquals(2, tunnels.tunnels.size)
        assertEquals(along[2], tunnels.tunnels[0].startAlong, 0.5)
        assertEquals(along[5], tunnels.tunnels[0].endAlong, 0.5)
        assertEquals(along[7], tunnels.tunnels[1].startAlong, 0.5)
        assertEquals(along[10], tunnels.tunnels[1].endAlong, 0.5)

        assertEquals(90.0 / 3.6, tunnels.speedAt(along[2] + 10.0)!!, 0.05)
        assertEquals(60.0 / 3.6, tunnels.speedAt(along[3] + 10.0)!!, 0.05)
        assertNull(tunnels.tunnelAt(along[6]))
        assertEquals(tunnels.tunnels[1], tunnels.nextTunnelAhead(along[6]))
    }

    @Test
    fun advanceAlongRouteRespectsPerEdgeSpeedCapWithoutExceedingUserSpeed() {
        val points = List(11) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) }
        val along = cumulativeMeters(points)
        val route = Route(points = points, seconds = 60.0, meters = along.last())
        val tunnels =
            RouteTunnels(
                tunnels = listOf(RouteTunnel(along[1], along[9])),
                speedSpans =
                    listOf(
                        RouteSpeedSpan(along[0], along[4], 30.0), // road 108 km/h
                        RouteSpeedSpan(along[4], along[6], 15.0), // slower 54 km/h stretch
                        RouteSpeedSpan(along[6], along[10], 30.0), // road 108 km/h again
                    ),
            )
        // User drives 25 m/s (90 km/h):
        // Over [along[2]..along[4]] (~200 m): 25 m/s -> 8.0 s.
        // Over [along[4]..along[6]] (~200 m): capped to 15 m/s -> 13.33 s.
        // Remaining 10 s out of 31.33 s at 25 m/s -> 250 m past along[6].
        val tTo4 = (along[4] - along[2]) / 25.0
        val t4To6 = (along[6] - along[4]) / 15.0
        val dt = tTo4 + t4To6 + 10.0
        val result = advanceAlongRoute(route, along[2], dt, userSpeedMps = 25.0, routeTunnels = tunnels, maxAlong = along[9])
        assertEquals(along[6] + 250.0, result, 1.0)
        assertTrue(result <= along[9])
    }

    @Test
    fun parseValhallaTraceAttributesReadsTunnelFlagAndMilesSpeedConversion() {
        val milesJson =
            """{"units":"miles","admins":[{"country_code":"GB"}],""" +
                """"edges":[{"tunnel":true,"toll":false,"length":1.0,"speed":50.0,""" +
                """"begin_shape_index":0,"end_shape_index":3,"end_node":{"admin_index":0}}]}"""
        val parsed = parseValhallaTraceAttributes(milesJson)
        assertEquals(1, parsed.edges.size)
        val edge = parsed.edges.single()
        assertTrue(edge.tunnel)
        assertEquals(1.609344, edge.lengthKm, 0.001)
        assertEquals(80.4672, edge.speedKmh, 0.01)
    }
}
