package to.pubky.maps.routing

import kotlin.test.Test
import kotlin.test.assertEquals

class TabLineTest {
    private val tab = 120f
    private val min = 24f

    @Test
    fun theLineIsAsWideAsThePickedTabsIconAndWordAndCentredUnderIt() {
        // At the largest font "Car" with its icon is 75 wide: the line spans all of it, not 48.
        assertEquals(22.5f to 75f, tabLine(0f, listOf(75f, 80f, 85f), tab, min))
        assertEquals(257.5f to 85f, tabLine(2f, listOf(75f, 80f, 85f), tab, min))
    }

    @Test
    fun aNarrowTabStillGetsTheShortestLineAndAWideOneNoMoreThanTheTab() {
        assertEquals(48f to min, tabLine(0f, listOf(10f, 80f, 85f), tab, min))
        assertEquals(120f to tab, tabLine(1f, listOf(75f, 200f, 85f), tab, min))
        // A tab not measured yet (0) draws the shortest line, not none.
        assertEquals(48f to min, tabLine(0f, listOf(0f, 0f, 0f), tab, min))
    }

    @Test
    fun onTheWayBetweenTwoTabsTheWidthGoesFromOnesToTheOthers() {
        val (start, width) = tabLine(0.5f, listOf(60f, 80f, 85f), tab, min)
        assertEquals(70f, width)
        assertEquals(120f - 35f, start)
    }

    @Test
    fun aSpringPastTheEndTabKeepsTheEndTabsWidthAndGoesOnSliding() {
        val (pastEnd, endWidth) = tabLine(2.05f, listOf(75f, 80f, 85f), tab, min)
        assertEquals(85f, endWidth)
        assertEquals(tab * 2.55f - 42.5f, pastEnd, 0.01f)
        val (beforeStart, startWidth) = tabLine(-0.05f, listOf(75f, 80f, 85f), tab, min)
        assertEquals(75f, startWidth)
        assertEquals(tab * 0.45f - 37.5f, beforeStart, 0.01f)
    }
}
