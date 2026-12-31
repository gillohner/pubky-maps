package to.pubky.maps.routes

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

class Polyline5Test {
    @Test
    fun simplifyRoutePointsKeepsBendAndDropsCollinearPointsAcrossAntimeridianEastbound() {
        val start = GeoPoint(-16.80, 179.95)
        val collinearWest = GeoPoint(-16.80, 179.98)
        val collinearEast = GeoPoint(-16.80, -179.99)
        val bend = GeoPoint(-16.795, -179.96)
        val end = GeoPoint(-16.80, -179.95)

        val simplified = simplifyRoutePoints(listOf(start, collinearWest, collinearEast, bend, end)) { it.size <= 3 }

        assertEquals(listOf(start, bend, end), simplified)
    }

    @Test
    fun simplifyRoutePointsKeepsBendAndDropsCollinearPointsAcrossAntimeridianWestbound() {
        val start = GeoPoint(-16.80, -179.95)
        val bend = GeoPoint(-16.795, -179.96)
        val collinearEast = GeoPoint(-16.80, -179.99)
        val collinearWest = GeoPoint(-16.80, 179.98)
        val end = GeoPoint(-16.80, 179.95)

        val simplified = simplifyRoutePoints(listOf(start, bend, collinearEast, collinearWest, end)) { it.size <= 3 }

        assertEquals(listOf(start, bend, end), simplified)
    }

    @Test
    fun simplifyRoutePointsTreatsPlusAndMinus180AsSameMeridian() {
        val start = GeoPoint(0.0, 180.0)
        val near = GeoPoint(0.01, -179.99)
        val antipode = GeoPoint(0.0, 0.0)
        val end = GeoPoint(0.0, -180.0)

        val simplified = simplifyRoutePoints(listOf(start, near, antipode, end)) { it.size <= 3 }

        assertEquals(listOf(start, antipode, end), simplified)
    }

    @Test
    fun simplifyRoutePointsAccountsForLatitudeCosineScale() {
        val start = GeoPoint(70.00, 20.00)
        // 0.01 deg east at lat 70 is ~380 m (would look ~1112 m unscaled), while 0.005 deg north is ~556 m.
        val lonBend = GeoPoint(70.015, 20.01)
        val corner = GeoPoint(70.03, 20.00)
        val latBend = GeoPoint(70.035, 20.02)
        val end = GeoPoint(70.03, 20.04)

        val simplified = simplifyRoutePoints(listOf(start, lonBend, corner, latBend, end)) { it.size <= 4 }

        assertEquals(listOf(start, corner, latBend, end), simplified)
    }

    @Test
    fun simplifyRoutePointsPreservesDenseAntimeridianCornerWhenTrimmingToBudget() {
        val points = ArrayList<GeoPoint>(45_001)
        val start = GeoPoint(-16.80000, 179.95000)
        val corner = GeoPoint(-16.78000, -179.99000)
        val end = GeoPoint(-16.80000, -179.95000)
        val firstLegCount = 22_500
        points += start
        for (i in 1 until firstLegCount) {
            val f = i.toDouble() / firstLegCount
            val lon = wrapLon(179.95 + f * 0.06)
            points += GeoPoint(-16.80 + f * 0.02, lon)
        }
        points += corner
        for (i in 1 until firstLegCount) {
            val f = i.toDouble() / firstLegCount
            val lon = wrapLon(-179.99 + f * 0.04)
            points += GeoPoint(-16.78 - f * 0.02, lon)
        }
        points += end

        val simplified = simplifyRoutePoints(points) { it.size <= 3 }
        val encoded = Polyline5.encode(simplified)
        val decoded = assertNotNull(Polyline5.decodeOrNull(encoded))

        assertEquals(listOf(start, corner, end), simplified)
        assertEquals(listOf(start, corner, end), decoded)
    }

    private fun wrapLon(lon: Double): Double = (((lon + 180.0) % 360.0) + 360.0) % 360.0 - 180.0
}
