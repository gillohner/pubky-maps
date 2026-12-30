package to.pubky.maps.place

import kotlin.test.Test
import kotlin.test.assertEquals

class SplitViewBoxesTest {
    @Test
    fun aViewIsOneBoxOrTwoAcrossTheAntimeridianOrTheWholeWidth() {
        assertEquals(listOf(GeoBox(8.25, 47.0, 8.5, 47.125)), splitViewBoxes(8.25, 47.0, 8.5, 47.125))
        assertEquals(listOf(GeoBox(8.25, 47.0, 8.5, 47.125)), splitViewBoxes(368.25, 47.0, 368.5, 47.125))
        assertEquals(
            listOf(GeoBox(179.0, -17.0, 180.0, -16.0), GeoBox(-180.0, -17.0, -179.0, -16.0)),
            splitViewBoxes(179.0, -17.0, 181.0, -16.0),
        )
        assertEquals(listOf(GeoBox(-180.0, -85.0, 180.0, 85.0)), splitViewBoxes(-200.0, -85.0, 200.0, 85.0))
        // A view reaching over a pole is cut to it.
        assertEquals(listOf(GeoBox(9.0, 89.0, 11.0, 90.0)), splitViewBoxes(9.0, 89.0, 11.0, 95.0))
    }

    @Test
    fun aViewWithACoordinateThatIsNotANumberGivesNoBox() {
        val nan = Double.NaN
        val inf = Double.POSITIVE_INFINITY
        val views =
            listOf(
                listOf(nan, 47.0, 8.4, 47.1),
                listOf(8.2, 47.0, nan, 47.1),
                listOf(nan, 47.0, nan, 47.1),
                listOf(8.2, nan, 8.4, 47.1),
                listOf(8.2, 47.0, 8.4, nan),
                // Both longitudes infinite: their width is not a number.
                listOf(-inf, 47.0, -inf, 47.1),
                listOf(inf, 47.0, inf, 47.1),
            )
        for ((west, south, east, north) in views) {
            assertEquals(emptyList(), splitViewBoxes(west, south, east, north), "view $west $south $east $north")
        }
        assertEquals(emptyList(), splitBoxesAround(lat = 47.05, lon = nan, radiusMeters = 500.0))
        assertEquals(emptyList(), splitBoxesAround(lat = nan, lon = 8.3, radiusMeters = 500.0))
    }
}
