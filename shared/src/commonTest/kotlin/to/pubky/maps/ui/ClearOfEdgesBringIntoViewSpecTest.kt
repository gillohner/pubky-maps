package to.pubky.maps.ui

import androidx.compose.foundation.gestures.BringIntoViewSpec
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A focused item in a faded sideways row comes to rest the fade's length inside the edge, not flush
 * with it; one already clear of both fades stays where it is, and one too wide for the room between
 * them gets what is left.
 */
class ClearOfEdgesBringIntoViewSpecTest {
    private val spec = ClearOfEdgesBringIntoViewSpec(object : BringIntoViewSpec {}, clearPx = 32f)

    @Test
    fun anItemPastTheEndScrollsInUntilItIsClearOfTheEndFade() {
        // 400 px row, an 80 px chip from 360 to 440: it ends 32 px inside the edge, at 368.
        assertEquals(72f, spec.calculateScrollDistance(offset = 360f, size = 80f, containerSize = 400f))
    }

    @Test
    fun anItemInTheEndFadeScrollsOutOfIt() {
        // Whole in view, 300 to 380, but its last 12 px lie in the fade.
        assertEquals(12f, spec.calculateScrollDistance(offset = 300f, size = 80f, containerSize = 400f))
    }

    @Test
    fun anItemPastTheStartScrollsInUntilItIsClearOfTheStartFade() {
        assertEquals(-52f, spec.calculateScrollDistance(offset = -20f, size = 80f, containerSize = 400f))
    }

    @Test
    fun anItemClearOfBothFadesDoesNotMove() {
        assertEquals(0f, spec.calculateScrollDistance(offset = 32f, size = 80f, containerSize = 400f))
        assertEquals(0f, spec.calculateScrollDistance(offset = 288f, size = 80f, containerSize = 400f))
    }

    @Test
    fun anItemTooWideForTheRoomBetweenTheFadesGetsWhatIsLeft() {
        // 360 px in a 400 px row leaves 20 px at each side: it comes to rest from 20 to 380.
        assertEquals(30f, spec.calculateScrollDistance(offset = 50f, size = 360f, containerSize = 400f))
        // Wider than the row: no room is kept, the default spec decides.
        assertEquals(0f, spec.calculateScrollDistance(offset = -10f, size = 420f, containerSize = 400f))
    }
}
