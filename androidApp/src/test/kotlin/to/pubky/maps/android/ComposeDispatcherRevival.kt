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
 * Compose keeps one [AndroidUiDispatcher] for the main thread for the whole JVM, and Robolectric keeps
 * that thread and its Choreographer from test to test. The dispatcher posts itself once to the looper
 * (for coroutines) and once to the Choreographer (for frames), and posts again only after those ran.
 * When a test ends with such a post waiting (work dispatched after the test's last idle, from the main
 * thread or another one), Robolectric's reset throws the post away, the dispatcher still counts it as
 * waiting, and every later test in that JVM draws only its first composition: no effect runs, nothing
 * recomposes. A `captureRoboImage { }` screenshot (it uses this dispatcher; a Compose test rule drives
 * its own) then shows another screen than the reference: main's run 46459781123 drew the New collection
 * form without its Title focused (write-lists-new), in the three of its four cases that ran after the
 * moment it broke. Which test ends that way depends on timing, so it was seen once on CI and never here.
 *
 * Clearing the two "posted" flags is enough: the dispatcher's queues keep what the reset left there, and
 * the next coroutine or frame asked for posts the dispatcher again and runs it all. Posting from here
 * does not work, as Robolectric's setup after this hook drops those posts. It reads Compose's private
 * fields; a Compose that renames them fails every test of the module at once, which says where to look.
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
