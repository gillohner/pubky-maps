package to.pubky.maps.routing

import androidx.compose.ui.unit.dp
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When a trip page's times go above the stop names instead of in their own column. */
class TransitTimesInlineTest {
    @Test
    fun aPhoneKeepsTheTimeColumnAtEveryFontSize() {
        // A 412 dp phone, a 360 dp phone and a 238 dp split screen at 100 %: the timeline is 32 dp narrower.
        assertFalse(transitTimesInline(380.dp, 2f))
        assertFalse(transitTimesInline(328.dp, 2f))
        assertFalse(transitTimesInline(206.dp, 1f))
    }

    @Test
    fun aNarrowWindowAtALargeFontPutsTheTimesAboveTheStops() {
        assertTrue(transitTimesInline(206.dp, 2f))
        assertTrue(transitTimesInline(248.dp, 2f))
        assertTrue(transitTimesInline(206.dp, 1.3f))
    }
}
