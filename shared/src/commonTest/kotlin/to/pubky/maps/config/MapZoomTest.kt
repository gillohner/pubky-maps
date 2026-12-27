package to.pubky.maps.config

import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class MapZoomTest {
    @Test
    fun reachesMatchesThirtyTwoBitMapLibreZoomComparison() {
        assertTrue(14.0 reaches 14)
        assertTrue((14.0 - 2e-9) reaches 14)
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
}
