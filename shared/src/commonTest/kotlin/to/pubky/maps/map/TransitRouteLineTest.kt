package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitStopPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.time.Instant

class TransitRouteLineTest {
    private val p1 = GeoPoint(47.0502, 8.3093)
    private val p2 = GeoPoint(47.0510, 8.3100)
    private val pMid = GeoPoint(47.1737, 8.5150)
    private val p3 = GeoPoint(47.3769, 8.5417)

    @Test
    fun separatesWalkLegsTransitLegsIntermediateAndMajorStops() {
        val trip =
            TransitItinerary(
                id = "t1",
                startTime = Instant.fromEpochSeconds(1798229000),
                endTime = Instant.fromEpochSeconds(1798232000),
                durationSeconds = 3000,
                transfers = 0,
                legs =
                    listOf(
                        TransitLeg(
                            mode = TransitLegMode.Walk,
                            routeShortName = null,
                            routeLongName = null,
                            routeColorHex = null,
                            routeTextColorHex = null,
                            headsign = null,
                            agencyName = null,
                            from = TransitStopPoint("Start", p1),
                            to = TransitStopPoint("Luzern", p2),
                            durationSeconds = 300,
                            distanceMeters = 340.0,
                            points = listOf(p1, p2),
                            intermediateStops = emptyList(),
                            realTime = false,
                            cancelled = false,
                        ),
                        TransitLeg(
                            mode = TransitLegMode.RegionalRail,
                            routeShortName = "IR70",
                            routeLongName = null,
                            routeColorHex = "1f6fb2",
                            routeTextColorHex = "ffffff",
                            headsign = "Zürich HB",
                            agencyName = "SBB",
                            from = TransitStopPoint("Luzern", p2),
                            to = TransitStopPoint("Zürich HB", p3),
                            durationSeconds = 2700,
                            distanceMeters = null,
                            points = listOf(p2, pMid, p3),
                            intermediateStops = listOf(TransitStopPoint("Zug", pMid)),
                            realTime = true,
                            cancelled = false,
                        ),
                    ),
            )

        assertEquals(1, transitWalkFeatures(trip).features.size)
        val legs = transitLegFeatures(trip).features
        assertEquals(1, legs.size)
        assertEquals("#1f6fb2", legs[0].properties["color"].toString().trim('"'))
        assertEquals(1, transitIntermediateStopFeatures(trip).features.size)
        assertEquals(2, transitMajorStopFeatures(trip).features.size)
        assertEquals(1, transitFocusedStopFeature(pMid).features.size)
    }
}
