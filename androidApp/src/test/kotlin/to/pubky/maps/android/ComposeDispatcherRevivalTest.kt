package to.pubky.maps.android

import android.os.Looper
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowPausedMessageQueue
import java.time.Duration

/**
 * A test that ends with work dispatched on Compose's main-thread dispatcher does not stop coroutines
 * and frames in the tests after it ([ComposeDispatcherRevival]). The tests run in name order in one JVM.
 * Reviving while a post of the running test still waits posts again and runs every coroutine and frame once.
 */
@RunWith(RobolectricTestRunner::class)
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ComposeDispatcherRevivalTest {
    @Test
    fun a_endsWithWorkWaiting() {
        // Dispatched and never run before the test ends, as work another thread sends after the last idle.
        CoroutineScope(AndroidUiDispatcher.Main).launch { withFrameNanos { } }
    }

    @Test
    fun b_nextTestRunsCoroutinesAndFrames() {
        var ran = false
        var framed = false
        CoroutineScope(AndroidUiDispatcher.Main).launch {
            ran = true
            withFrameNanos { framed = true }
        }
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("a coroutine dispatched on the main thread ran", ran)
        assertTrue("a frame asked for on the main thread came", framed)
    }

    @Test
    fun c_revivingWhileAPostWaitsPostsAgainAndRunsEverythingOnce() {
        var first = 0
        var second = 0
        val frameTimes = mutableListOf<Long>()
        val queue = Shadow.extract<ShadowPausedMessageQueue>(Looper.getMainLooper().queue)
        val scope = CoroutineScope(AndroidUiDispatcher.Main)
        scope.launch {
            first++
            // Asks for frames from inside a frame, as the Recomposer and an animation do.
            repeat(3) { withFrameNanos { frameTimes += it } }
        }
        val waiting = queue.internalGetSize()
        // The flags are set and their posts are real: reviving makes the next dispatch post again.
        ComposeDispatcherRevival.revive()
        scope.launch { second++ }
        assertTrue("the dispatch after reviving posted again", queue.internalGetSize() > waiting)
        repeat(5) { shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(20)) }
        assertEquals("the first coroutine ran once", 1, first)
        assertEquals("the second coroutine ran once", 1, second)
        assertEquals("every frame asked for came, once", 3, frameTimes.size)
        // The second frame callback may run a frame again in the same vsync: never with an earlier time.
        assertEquals("frame times never go back", frameTimes.sorted(), frameTimes)
    }

    @Test
    fun d_setPostedTrueFailsWhenDispatcherWasNotCreated() {
        val uninitialized = lazy<Any> { error("must not initialize") }
        assertFalse(ComposeDispatcherRevival.setPosted(false, uninitialized))
        assertThrows(IllegalStateException::class.java) {
            ComposeDispatcherRevival.setPosted(true, uninitialized)
        }
        AndroidUiDispatcher.Main
        assertTrue(ComposeDispatcherRevival.setPosted(true))
        assertTrue(ComposeDispatcherRevival.revive())
    }
}
