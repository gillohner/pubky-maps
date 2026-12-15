package to.pubky.maps.map

import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How far from a tapped line of street view's coverage its photos are looked for. */
class StreetPhotoCoverageTest {
    @Test
    fun aLineTapReachesAsFarAsTheTapsSlopCoversAtTheZoom() {
        // Zoom 12 at the equator: 19.1 m a dp, 16 dp half again: about 459 m.
        assertTrue(abs(lineTapRadiusM(0.0, 12.0) - 459) < 1, "${lineTapRadiusM(0.0, 12.0)}")
        // Closer in, at least 15 m; far out, at most 2 km.
        assertEquals(15.0, lineTapRadiusM(47.0, 19.0))
        assertEquals(2_000.0, lineTapRadiusM(47.0, 7.0))
        // Further north the ground under a dp is smaller.
        assertTrue(lineTapRadiusM(60.0, 13.0) < lineTapRadiusM(0.0, 13.0))
    }
}
