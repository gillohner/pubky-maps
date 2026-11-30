package to.pubky.maps.android

import android.os.Looper
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.platform.AndroidUiDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import org.junit.Assert.assertTrue
import org.junit.FixMethodOrder
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf

/**
 * A test that ends with work dispatched on Compose's main-thread dispatcher does not stop coroutines
 * and frames in the tests after it ([ComposeDispatcherRevival]). The two run in name order in one JVM.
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
}
