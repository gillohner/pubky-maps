package to.pubky.maps.android

import androidx.compose.ui.platform.AndroidUiDispatcher
import org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin
import kotlin.coroutines.ContinuationInterceptor
import kotlin.coroutines.CoroutineContext

/**
 * Before every Robolectric test, lets Compose's main-thread dispatcher post itself again, in case the
 * test before ended while its posts were waiting. Registered for every test of this module in
 * `META-INF/services/org.robolectric.pluginapi.TestEnvironmentLifecyclePlugin`.
 *
 * Compose keeps one [AndroidUiDispatcher] for the main thread per Robolectric sandbox, and Robolectric
 * keeps that thread and its Choreographer from test to test. The dispatcher posts itself once to the
 * looper (for coroutines) and once to the Choreographer (for frames), and posts again only after those
 * ran. When a test ends with such a post waiting (work dispatched after the test's last idle, from the
 * main thread or another one), Robolectric's reset throws the post away and the dispatcher still counts
 * it as waiting. Every later composition on it in that sandbox then stays at its first composition: no
 * effect runs, nothing recomposes. A `captureRoboImage { }` screenshot composes on it (a Compose test
 * rule drives its own), so it shows another screen than the reference, as write-lists-new did with its
 * Title not focused. Which test ends that way depends on timing, so it fails rarely and by surprise.
 *
 * Clearing the two "posted" flags is enough: the dispatcher's queues keep what the reset left there, and
 * the next coroutine or frame asked for posts the dispatcher again and runs it all. Posting from here
 * does not work, as Robolectric resets the loopers after this hook. For the same reason, work another
 * thread dispatches in the moment between this hook and that reset still gets stuck; Robolectric has no
 * later hook. It reads Compose's private fields; a Compose that renames them fails every test of the
 * module at once, which says where to look.
 */
class ComposeDispatcherRevival : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        // Before any test made it, nothing can be waiting.
        val made = field("Main\$delegate").get(null) as Lazy<*>
        if (!made.isInitialized()) return
        val dispatcher = (made.value as CoroutineContext)[ContinuationInterceptor] as AndroidUiDispatcher
        // Other threads dispatch under this lock too.
        synchronized(field("lock").get(dispatcher)) {
            field("scheduledTrampolineDispatch").setBoolean(dispatcher, false)
            field("scheduledFrameDispatch").setBoolean(dispatcher, false)
        }
    }

    private fun field(name: String) = AndroidUiDispatcher::class.java.getDeclaredField(name).apply { isAccessible = true }
}
