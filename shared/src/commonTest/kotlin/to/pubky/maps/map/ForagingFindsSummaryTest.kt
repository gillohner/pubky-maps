package to.pubky.maps.map

import to.pubky.maps.config.DistanceUnit
import kotlin.test.Test
import kotlin.test.assertEquals

class ForagingFindsSummaryTest {
    @Test
    fun oneFindIsNotAtItsExactSpot() {
        assertEquals(
            "1 find in 1 area of about 1\u00A0km, not its exact spot",
            foragingFindsSummary(finds = 1, areas = 1, unit = DistanceUnit.Kilometres),
        )
    }

    @Test
    fun severalFindsAreNotAtTheirExactSpots() {
        assertEquals(
            "2 finds in 1 area of about 1\u00A0km, not their exact spots",
            foragingFindsSummary(finds = 2, areas = 1, unit = DistanceUnit.Kilometres),
        )
        assertEquals(
            "3 finds in 2 areas of about 0.6\u00A0mi, not their exact spots",
            foragingFindsSummary(finds = 3, areas = 2, unit = DistanceUnit.MilesFeet),
        )
    }
}
