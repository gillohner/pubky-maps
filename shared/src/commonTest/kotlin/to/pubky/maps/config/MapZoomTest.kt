package to.pubky.maps.config

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MapZoomTest {
    @Test
    fun reachesMatchesThirtyTwoBitMapLibreZoomComparison() {
        assertTrue(14.0 reaches 14)
        assertTrue((14.0 - 2e-9) reaches 14)
        assertTrue(13.999999995021922 reaches 14)
        assertTrue((12.0 - 2e-9) reaches 12.0)
        assertFalse(13.99 reaches 14)
        assertFalse(13.9999 reaches 14)
    }

    @Test
    fun isPastIgnoresThirtyTwoBitFloatRoundingAboveLimit() {
        assertFalse(14.0 isPast 14.0)
        assertFalse((14.0 + 2e-9) isPast 14.0)
        assertFalse(13.99 isPast 14.0)
        assertTrue(14.01 isPast 14.0)
        assertTrue(14.1 isPast 14)
    }

    @Test
    fun layerMinZoomAcceptsEveryZoomWhereReachesHolds() {
        assertEquals(0f, layerMinZoom(0))
        // 6..18 covers every app layer's minZoom / paired dot maxZoom boundary.
        for (limit in listOf(3, 6, 7, 10, 11, 12, 13, 14, 15, 16, 17, 18)) {
            val layerMin = layerMinZoom(limit).toDouble()
            assertTrue(layerMin < limit.toDouble(), "expected $layerMin < $limit")
            // Exact zoom rested by a zoom-to-limit flight (seen on device: 13.999999995021922 for z=14).
            val settled = limit.toDouble() - 5e-9
            assertTrue(settled reaches limit, "expected $settled reaches $limit")
            assertTrue(settled >= layerMin, "expected $settled >= $layerMin for limit=$limit")
            // Anything rejected by reaches stays rejected just below the 32-bit threshold.
            val below = limit.toDouble() - 1e-4
            assertFalse(below reaches limit)
            assertTrue(below < layerMin, "expected $below < $layerMin")
        }
    }
}
