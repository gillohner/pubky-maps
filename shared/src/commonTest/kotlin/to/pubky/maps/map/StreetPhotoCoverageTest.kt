package to.pubky.maps.map

import kotlinx.coroutines.test.runTest
import to.pubky.maps.place.StreetViewStart
import kotlin.math.abs
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** How far from a tapped line of street view's coverage its photos are looked for, and what a map tap opens. */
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

    @Test
    fun aPlaceUnderATapOpensBeforeStreetViewWhichIsAskedOnlyWithoutOne() =
        runTest {
            val street = StreetViewStart.AtId("p1")
            var streetAsked = 0
            val askStreet: suspend () -> StreetViewStart? = {
                streetAsked++
                street
            }
            assertEquals(MapTap.Place("café"), mapTapAt(coverage = true, placeAt = { "café" }, streetAt = askStreet))
            assertEquals(0, streetAsked)
            assertEquals(MapTap.Street(street), mapTapAt(coverage = true, placeAt = { null }, streetAt = askStreet))
            assertEquals(1, streetAsked)
            // The coverage not drawn: never asked.
            assertEquals(MapTap.Empty, mapTapAt<String>(coverage = false, placeAt = { null }, streetAt = askStreet))
            assertEquals(1, streetAsked)
            // Drawn but not hit: the map's empty tap.
            assertEquals(MapTap.Empty, mapTapAt<String>(coverage = true, placeAt = { null }, streetAt = { null }))
        }
}
