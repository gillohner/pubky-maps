package to.pubky.maps.android

import android.app.Activity
import android.app.Application
import android.os.Bundle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Whether one of the app's activities is started (visible). Created in
 * [PubkyMapsApplication.onCreate], before any activity starts: a tracker registered later (the
 * guidance runtime is built lazily, inside the first composition) misses the first activity's start
 * and would take a visible app for one in the background.
 */
class AppForeground(
    application: Application,
) {
    private val started = MutableStateFlow(false)
    val inForeground: StateFlow<Boolean> = started.asStateFlow()

    // Lifecycle callbacks all run on the main thread.
    private var startedActivities = 0

    init {
        application.registerActivityLifecycleCallbacks(
            object : Application.ActivityLifecycleCallbacks {
                override fun onActivityStarted(activity: Activity) {
                    startedActivities += 1
                    started.value = true
                }

                override fun onActivityStopped(activity: Activity) {
                    startedActivities = (startedActivities - 1).coerceAtLeast(0)
                    started.value = startedActivities > 0
                }

                override fun onActivityCreated(
                    activity: Activity,
                    savedInstanceState: Bundle?,
                ) = Unit

                override fun onActivityResumed(activity: Activity) = Unit

                override fun onActivityPaused(activity: Activity) = Unit

                override fun onActivitySaveInstanceState(
                    activity: Activity,
                    outState: Bundle,
                ) = Unit

                override fun onActivityDestroyed(activity: Activity) = Unit
            },
        )
    }
}
