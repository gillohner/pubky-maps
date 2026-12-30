package to.pubky.maps.android

import android.app.Activity
import android.app.Application
import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.view.WindowManager
import androidx.core.content.ContextCompat
import to.pubky.maps.config.AppSettings
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.shouldStartLockedGuidance

/**
 * Watches `MainActivity.onPause` (when `PowerManager.isInteractive == false`) and `ACTION_SCREEN_OFF`
 * as a second try when no page was created, so [LockedGuidanceActivity] launches once when the
 * screen turns off during active pre-arrival guidance on a secure lock device, leaving `MainActivity`
 * untouched behind the OS lock screen.
 */
class AndroidLockScreenGuidance(
    private val application: Application,
    private val directions: () -> DirectionsController?,
    private val settings: () -> AppSettings?,
    private val serviceRunning: () -> Boolean,
    private val isDeviceSecure: () -> Boolean = {
        application.getSystemService(KeyguardManager::class.java)?.isDeviceSecure == true
    },
    private val isInteractive: () -> Boolean = {
        application.getSystemService(PowerManager::class.java)?.isInteractive != false
    },
    private val startLockedGuidance: (Activity?) -> Unit = { activity ->
        val caller = activity ?: application
        caller.startActivity(LockedGuidanceActivity.createIntent(caller))
    },
) {
    private var registered = false
    private var mainResumed = false
    private var mainInFrontForScreenOff = false
    private var onMapDestination = false
    private var pauseTriedThisSleep = false
    private var screenOffTriedThisSleep = false
    private var lockedGuidanceCreated = false

    private val screenReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                when (intent?.action) {
                    Intent.ACTION_SCREEN_OFF -> onScreenOff()
                    Intent.ACTION_SCREEN_ON, Intent.ACTION_USER_PRESENT -> onScreenInteractive()
                }
            }
        }

    fun onMainStarted() {
        ensureRegistered()
    }

    fun onMainResumed() {
        ensureRegistered()
        mainResumed = true
        mainInFrontForScreenOff = true
        pauseTriedThisSleep = false
        screenOffTriedThisSleep = false
        lockedGuidanceCreated = false
    }

    fun onMainPaused(activity: Activity? = null) {
        mainResumed = false
        if (activity?.isChangingConfigurations == true || isInteractive()) {
            // Paused for a dialog, another app, split screen, recents, or configuration change:
            // never launch on pause and clear mainInFrontForScreenOff so a later sleep does not.
            mainInFrontForScreenOff = false
            return
        }
        val tryPause = !pauseTriedThisSleep && !screenOffTriedThisSleep && !lockedGuidanceCreated
        if (!tryPause) return
        val allowed =
            shouldStartLockedGuidance(
                directions = directions()?.directions?.value,
                settings = settings(),
                serviceRunning = serviceRunning(),
                mainInFront = mainInFrontForScreenOff,
                onMapDestination = onMapDestination,
                deviceSecure = isDeviceSecure(),
            )
        if (allowed) {
            pauseTriedThisSleep = true
            runCatching { startLockedGuidance(activity) }
        }
    }

    fun onMainStopped(force: Boolean = false) {
        mainResumed = false
        // A screen-off sleep marks PowerManager non-interactive before Activity.onStop() may run;
        // keep mainInFrontForScreenOff for the pending ACTION_SCREEN_OFF, and clear it immediately
        // when the user left MainActivity while the screen stayed on (or when destroyed).
        if (force || isInteractive()) {
            mainInFrontForScreenOff = false
        }
    }

    fun onLockedGuidanceCreated() {
        lockedGuidanceCreated = true
    }

    fun onMapDestinationChanged(onMap: Boolean) {
        onMapDestination = onMap
    }

    internal fun onScreenOff() {
        val tryScreenOff = !lockedGuidanceCreated && !screenOffTriedThisSleep
        val allowed =
            tryScreenOff &&
                shouldStartLockedGuidance(
                    directions = directions()?.directions?.value,
                    settings = settings(),
                    serviceRunning = serviceRunning(),
                    mainInFront = mainInFrontForScreenOff,
                    onMapDestination = onMapDestination,
                    deviceSecure = isDeviceSecure(),
                )
        mainInFrontForScreenOff = false
        if (tryScreenOff) {
            screenOffTriedThisSleep = true
        }
        if (allowed) {
            runCatching { startLockedGuidance(null) }
        }
    }

    internal fun onScreenInteractive() {
        mainInFrontForScreenOff = mainResumed
        if (mainResumed) {
            pauseTriedThisSleep = false
            screenOffTriedThisSleep = false
            lockedGuidanceCreated = false
        }
    }

    fun unregister() {
        if (!registered) return
        registered = false
        runCatching { application.unregisterReceiver(screenReceiver) }
    }

    private fun ensureRegistered() {
        if (registered) return
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_OFF)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_USER_PRESENT)
            }
        ContextCompat.registerReceiver(application, screenReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        registered = true
    }
}

internal var onShowWhenLockedForTest: ((Activity, Boolean) -> Unit)? = null

internal fun applyShowWhenLockedFlag(
    activity: Activity,
    showWhenLocked: Boolean,
) {
    onShowWhenLockedForTest?.invoke(activity, showWhenLocked)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
        activity.setShowWhenLocked(showWhenLocked)
    } else {
        // Activity.setShowWhenLocked was added in API 27; API 26 uses the window flag.
        @Suppress("DEPRECATION")
        if (showWhenLocked) {
            activity.window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        } else {
            activity.window.clearFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }
    }
}

internal fun applyRecentsScreenshotFlag(
    activity: Activity,
    enabled: Boolean,
) {
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        activity.setRecentsScreenshotEnabled(enabled)
    }
}
