package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.test.junit4.v2.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.map.rememberRouteLineStop

/**
 * The route line's draw-in, apart from the map's layers (MapLibre does not draw on the JVM): a new
 * route's line is cut from its start and grows to its end in 600 ms, once; a line the map had drawn
 * before stands whole from the first frame; another route draws in again (a stop edited while the
 * line draws in: `RouteOverlayOrderTest`).
 */
@RunWith(RobolectricTestRunner::class)
class RouteLineDrawInTest {
    @get:Rule
    val compose = createComposeRule()

    private var route by mutableStateOf("1/osm:node/1")
    private var drawn by mutableStateOf(false)
    private var stop: Float? = Float.NaN
    private var drawnCalls = 0

    private fun show() {
        compose.mainClock.autoAdvance = false
        compose.setContent { stop = rememberRouteLineStop(route, drawn) { drawnCalls++ } }
    }

    @Test
    fun aNewLineGrowsFromItsStartToItsEndIn600MsAndIsThenWhole() {
        show()
        compose.mainClock.advanceTimeByFrame()
        assertEquals("cut at its start", 0.001f, stop!!, 0.01f)
        assertEquals(0, drawnCalls)
        val seen = mutableListOf<Float>()
        // The clock moves by whole frames of 16 ms: 20 of them are 320 ms.
        repeat(20) {
            compose.mainClock.advanceTimeByFrame()
            stop?.let(seen::add)
        }
        // Half way through its 600 ms: on its way, each frame further than the last.
        assertEquals("a cut on each frame: $seen", 20, seen.size)
        assertTrue("the line is still growing: $seen", seen.last() > 0.5f && seen.last() < 0.999f)
        assertEquals(seen.sorted(), seen)
        compose.mainClock.advanceTimeBy(400)
        assertNull("whole: no cut", stop)
        assertEquals(1, drawnCalls)
        // It stays whole, and is not told again.
        compose.mainClock.advanceTimeBy(1_000)
        assertNull(stop)
        assertEquals(1, drawnCalls)
    }

    @Test
    fun aLineTheMapHadDrawnStandsWholeAtOnce() {
        drawn = true
        show()
        compose.mainClock.advanceTimeByFrame()
        assertNull(stop)
        compose.mainClock.advanceTimeBy(300)
        assertNull(stop)
    }

    @Test
    fun anotherRouteDrawsInAgain() {
        show()
        compose.mainClock.advanceTimeBy(1_000)
        assertNull(stop)
        compose.runOnUiThread {
            route = "2/osm:node/1"
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.mainClock.advanceTimeBy(100)
        assertTrue("the new line is on its way: $stop", stop != null && stop!! < 0.9f)
        compose.mainClock.advanceTimeBy(700)
        assertNull(stop)
        assertEquals(2, drawnCalls)
    }
}

/** With Android's "Remove animations" (duration scale 0) a new route's line is whole as soon as it is composed. */
@RunWith(RobolectricTestRunner::class)
class RouteLineWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    @Test
    fun theLineIsThereAtOnce() {
        var stop: Float? = Float.NaN
        var drawnCalls = 0
        compose.mainClock.autoAdvance = false
        compose.setContent {
            stop = rememberRouteLineStop("1/osm:node/1", drawn = false) { drawnCalls++ }
        }
        // One frame to compose it, one for the animation, which ends on its first frame.
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        assertNull(stop)
        assertEquals(1, drawnCalls)
    }
}
