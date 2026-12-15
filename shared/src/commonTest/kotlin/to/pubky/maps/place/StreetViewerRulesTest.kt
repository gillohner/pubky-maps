package to.pubky.maps.place

import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals

/** Where street view's arrows stand, what TalkBack says of them and of the view. */
class StreetViewerRulesTest {
    @Test
    fun anArrowInViewStandsOnTheRoadAtItsDirection() {
        // Straight ahead: the middle; 20° right in a 90° view: 0.5 + 20/90.
        assertEquals(ArrowPlace(0.5f), arrowPlace(0.0, 90.0))
        assertEquals((0.5 + 20.0 / 90).toFloat(), arrowPlace(20.0, 90.0).x)
        assertEquals((0.5 - 20.0 / 90).toFloat(), arrowPlace(-20.0, 90.0).x)
    }

    @Test
    fun anArrowOutOfViewStandsAtTheEdgeOfItsSideOrAtTheBottomWhenBehind() {
        assertEquals(ArrowPlace(0.92f), arrowPlace(80.0, 90.0))
        assertEquals(ArrowPlace(0.08f), arrowPlace(-80.0, 90.0))
        assertEquals(ArrowPlace(0.5f, behind = true), arrowPlace(180.0, 90.0))
        assertEquals(ArrowPlace(0.5f, behind = true), arrowPlace(-140.0, 360.0 * 0.3))
        // Near the edge of the view, still on its side, not cut by the screen's edge.
        assertEquals(ArrowPlace(0.92f), arrowPlace(44.0, 90.0))
    }

    @Test
    fun arrowsOnOneSpotSpreadOverItInTheOrderOfTheirDirection() {
        // Two behind (170° and -170°), two off the left edge of a 70° view (-60°, -100°), one ahead.
        val placed = spreadArrows(listOf(170.0, -170.0, -60.0, -100.0, 0.0), 70.0)
        assertEquals(listOf(true, true, false, false, false), placed.map { it.place.behind })
        // Behind, side by side around the middle: 170° (pointing down to the left) on the left.
        assertEquals(listOf(-0.5f, 0.5f), listOf(placed[0].spread, placed[1].spread))
        // At the left edge, the nearer to the view lowest, the other one arrow above.
        assertEquals(listOf(0f, 1f), listOf(placed[2].spread, placed[3].spread))
        assertEquals(0f, placed[4].spread)
    }

    @Test
    fun anArrowSaysWhichStepItIsHowFarAndWhichWay() {
        val at = GeoPoint(47.0, 8.0)
        assertEquals("Next photo, 6 m ahead", stepLabel(StreetLink("a", at, StreetLinkKind.Next), 6.4, 10.0))
        assertEquals("Previous photo, 5 m behind", stepLabel(StreetLink("b", at, StreetLinkKind.Previous), 5.0, -170.0))
        assertEquals("Other street, 12 m to the right", stepLabel(StreetLink("c", at, StreetLinkKind.Other), 12.0, 80.0))
        assertEquals("Other street, 1 m to the left", stepLabel(StreetLink("d", at, StreetLinkKind.Other), 0.3, -45.0))
    }

    @Test
    fun theViewIsNamedWithWhoTookThePhotoWhenAndWhichWayItLooks() {
        val photo = StreetPhoto("p", "https://x.test/t.jpg", "https://x.test/#p", "Koreller", "Jul 2025", null, null)
        assertEquals("Street view, photo by Koreller, Jul 2025, looking north-east", streetViewDescription(photo, 50.0))
        assertEquals("Street view, looking west", streetViewDescription(photo.copy(author = null, taken = null), 268.0))
        assertEquals(listOf("north", "north", "east", "south", "north-west"), listOf(0.0, 359.0, 95.0, -180.0, -40.0).map(::compassWord))
    }

    @Test
    fun anglesWrapAroundNorth() {
        assertEquals(20.0, angleBetween(350.0, 10.0))
        assertEquals(180.0, angleBetween(0.0, 180.0))
        assertEquals(-170.0, normalisedSigned(190.0))
        assertEquals(350.0, normalised(-10.0))
    }
}
