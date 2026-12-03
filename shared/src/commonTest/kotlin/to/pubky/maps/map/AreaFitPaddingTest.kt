package to.pubky.maps.map

import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class AreaFitPaddingTest {
    @Test
    fun anOfflineMapsAreaLandsUnderTheSearchBarAndAboveTheCredits() {
        val phone = areaFitPadding(DpSize(412.dp, 915.dp))
        assertEquals(112.dp, phone.top)
        assertEquals(56.dp, phone.bottom)
        assertEquals(32.dp, phone.left)
        assertEquals(32.dp, phone.right)
    }

    @Test
    fun aSmallMapKeepsAtLeastHalfOfItForTheArea() {
        // A phone on its side in a split screen: 168 dp of margins would leave 132 of 300 dp.
        val low = areaFitPadding(DpSize(915.dp, 300.dp))
        assertEquals(150f, (low.top + low.bottom).value, 0.5f)
        assertTrue(low.top > low.bottom)
        val narrow = areaFitPadding(DpSize(100.dp, 915.dp))
        assertEquals(25.dp, narrow.left)
        assertEquals(25.dp, narrow.right)
    }
}
