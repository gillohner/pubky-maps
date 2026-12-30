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
 * does not work, as Robolectric resets the loopers after this hook. Work another thread dispatches in
 * the moment between this hook and that reset (a `delay` of the test before, which resumes from
 * kotlinx' timer thread) still gets stuck, and Robolectric has no later hook: [ScreenshotTheme] calls
 * [revive] again as a capture's first composition starts, after the reset. It reads Compose's private
 * fields; a Compose that renames them fails every test of the module at once, which says where to look.
 */
class ComposeDispatcherRevival : TestEnvironmentLifecyclePlugin {
    override fun onSetupApplicationState() {
        revive()
    }

    companion object {
        /**
         * Clears the main-thread dispatcher's two "posted" flags, if a test made the dispatcher. A
         * waiting frame callback does not post itself again from here: it needs a later dispatch (a
         * coroutine or frame request) to schedule the dispatcher again. Safe while a real post of this
         * test is still waiting: that later dispatch posts a second time, so the dispatcher runs once
         * more from the looper and once more in the same vsync, where the second frame callback runs
         * the frame work asked for during the first again at the same frame time, which moves no
         * animation. Returns whether the dispatcher was made, so a composition can `remember` the call.
         */
        fun revive(): Boolean = setPosted(false)

        /**
         * Sets both "posted" flags to [posted]; `true` is what a reset that threw the posts away leaves (for
         * tests). Returns false, and does nothing, when [posted] is false and no test made the dispatcher
         * yet; fails when [posted] is true without one.
         */
        internal fun setPosted(
            posted: Boolean,
            mainDelegate: Lazy<*> = field("Main\$delegate").get(null) as Lazy<*>,
        ): Boolean {
            // Before any test made it, nothing can be waiting.
            if (!mainDelegate.isInitialized()) {
                check(!posted) { "Compose main dispatcher was never made" }
                return false
            }
            val dispatcher = (mainDelegate.value as CoroutineContext)[ContinuationInterceptor] as AndroidUiDispatcher
            val lock = checkNotNull(field("lock").get(dispatcher))
            // Other threads dispatch under this lock too.
            synchronized(lock) {
                field("scheduledTrampolineDispatch").setBoolean(dispatcher, posted)
                field("scheduledFrameDispatch").setBoolean(dispatcher, posted)
            }
            return true
        }

        private fun field(name: String) = AndroidUiDispatcher::class.java.getDeclaredField(name).apply { isAccessible = true }
    }
}
