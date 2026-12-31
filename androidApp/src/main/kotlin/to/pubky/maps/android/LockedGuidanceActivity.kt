package to.pubky.maps.android

import android.app.KeyguardManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Bundle
import android.os.PowerManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.remember
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import to.pubky.maps.AppTheme
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.map.LockedGuidancePage
import to.pubky.maps.map.mapStylesShown
import to.pubky.maps.offline.OfflineMaps
import to.pubky.maps.offline.regions.Regions
import to.pubky.maps.offline.wholeAreaBounds
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceBackground
import to.pubky.maps.routing.shouldFinishOnResumeForUnlock
import to.pubky.maps.routing.shouldKeepLockedGuidanceOpen

/** Dependencies resolved by [LockedGuidanceActivity] without touching its incoming [Intent]. */
internal interface LockedGuidanceHost {
    val directions: DirectionsController?
    val settingsRepository: SettingsRepository?
    val guidanceBackground: GuidanceBackground?
    val regions: Regions?
    val offlineMaps: OfflineMaps?
    val pageOverride: (@Composable (DirectionsController, SettingsRepository, () -> Unit) -> Unit)?
        get() = null

    fun prepareMapRuntime()

    fun onLockedGuidanceCreated() {}
}

private class ApplicationLockedGuidanceHost(
    private val app: PubkyMapsApplication,
) : LockedGuidanceHost {
    override val directions: DirectionsController? get() = app.activeDirectionsOrNull
    override val settingsRepository: SettingsRepository get() = app.settingsRepository
    override val guidanceBackground: GuidanceBackground? get() = app.activeGuidanceRuntimeOrNull
    override val regions: Regions get() = app.regions
    override val offlineMaps: OfflineMaps get() = app.offlineMaps

    override fun prepareMapRuntime() {
        app.prepareMapRuntime()
    }

    override fun onLockedGuidanceCreated() {
        app.lockScreenGuidance.onLockedGuidanceCreated()
    }
}

/**
 * Separate, unexported `singleInstance` activity with its own empty task affinity that displays
 * only [LockedGuidancePage] over Android's lock screen during active pre-arrival guidance. Never
 * reads its intent, never sets `turnScreenOn`, and finishes on unlock, End, arrival, or when
 * Settings → Privacy → **Show guidance on the lock screen** turns off.
 */
class LockedGuidanceActivity : ComponentActivity() {
    private var host: LockedGuidanceHost? = null
    private var receiverRegistered = false

    private val unlockReceiver =
        object : BroadcastReceiver() {
            override fun onReceive(
                context: Context?,
                intent: Intent?,
            ) {
                when (intent?.action) {
                    Intent.ACTION_USER_PRESENT -> {
                        finish()
                    }

                    Intent.ACTION_SCREEN_ON -> {
                        if (shouldFinishOnResumeForUnlock(interactive = true, keyguardLocked = isKeyguardLocked())) {
                            finish()
                        }
                    }
                }
            }
        }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val resolvedHost = testHost ?: (application as? PubkyMapsApplication)?.let(::ApplicationLockedGuidanceHost)
        val directions = resolvedHost?.directions
        val settingsRepo = resolvedHost?.settingsRepository
        if (directions == null || settingsRepo == null) {
            finish()
            return
        }
        val speechOwned = resolvedHost.guidanceBackground?.speechOwned
        if (speechOwned == null ||
            !shouldKeepLockedGuidanceOpen(directions.directions.value, settingsRepo.settings.value, speechOwned.value)
        ) {
            finish()
            return
        }
        host = resolvedHost
        resolvedHost.onLockedGuidanceCreated()
        resolvedHost.prepareMapRuntime()
        enableEdgeToEdge()
        applyShowWhenLockedFlag(this, true)
        applyRecentsScreenshotFlag(this, false)
        registerUnlockReceiver()

        lifecycleScope.launch {
            combine(directions.directions, settingsRepo.settings, speechOwned, ::Triple).collect { (open, settings, owned) ->
                if (!shouldKeepLockedGuidanceOpen(open, settings, owned)) {
                    finish()
                }
            }
        }

        setContent {
            val settings = settingsRepo.settings.collectAsState().value
            val phone =
                resolvedHost.regions
                    ?.downloads
                    ?.state
                    ?.collectAsStateWithLifecycle()
                    ?.value
            val hasRegions = phone != null && (phone.installed.isNotEmpty() || phone.world != null)
            val offlineState =
                resolvedHost.offlineMaps
                    ?.state
                    ?.collectAsStateWithLifecycle()
                    ?.value
            AppTheme(settings, onDarkChange = ::applyAppSystemBars) {
                if (settings != null) {
                    val override = resolvedHost.pageOverride
                    if (override != null) {
                        override(directions, settingsRepo, ::requestUnlock)
                    } else {
                        val onlineStyles = mapStylesShown(settings.servers)
                        val activeStyleUrls = remember(onlineStyles) { onlineStyles.mapTo(HashSet()) { it.url } }
                        val customAreas = wholeAreaBounds(offlineState, activeStyleUrls)
                        LockedGuidancePage(
                            directions = directions,
                            servers = settings.servers,
                            offlineMode = settings.offlineMode,
                            hasRegions = hasRegions,
                            customAreas = customAreas,
                            voiceGuidance = settings.voiceGuidance,
                            onVoiceGuidanceChange = { on -> settingsRepo.update { it.copy(voiceGuidance = on) } },
                            onRequestUnlock = ::requestUnlock,
                            guidanceBackground = resolvedHost.guidanceBackground,
                        )
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        // Never reads extras, actions, or URIs from intents.
        super.onNewIntent(intent)
    }

    override fun onResume() {
        super.onResume()
        finishIfUnlockedOrEnded()
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (hasFocus) {
            finishIfUnlockedOrEnded()
        }
    }

    override fun onDestroy() {
        if (receiverRegistered) {
            receiverRegistered = false
            runCatching { unregisterReceiver(unlockReceiver) }
        }
        super.onDestroy()
    }

    private fun finishIfUnlockedOrEnded() {
        if (shouldFinishOnResumeForUnlock(isInteractive(), isKeyguardLocked())) {
            finish()
            return
        }
        val h = host ?: return
        val d = h.directions?.directions?.value
        val s = h.settingsRepository?.settings?.value
        val owned = h.guidanceBackground?.speechOwned?.value == true
        if (!shouldKeepLockedGuidanceOpen(d, s, owned)) {
            finish()
        }
    }

    private fun requestUnlock() {
        val km = getSystemService(KeyguardManager::class.java)
        if (km == null || !km.isKeyguardLocked) {
            finish()
            return
        }
        if (isFinishing || isDestroyed) return
        km.requestDismissKeyguard(
            this,
            object : KeyguardManager.KeyguardDismissCallback() {
                override fun onDismissSucceeded() {
                    if (!isFinishing && !isDestroyed && !km.isKeyguardLocked) {
                        finish()
                    }
                }
            },
        )
    }

    private fun registerUnlockReceiver() {
        if (receiverRegistered) return
        val filter =
            IntentFilter().apply {
                addAction(Intent.ACTION_USER_PRESENT)
                addAction(Intent.ACTION_SCREEN_ON)
            }
        ContextCompat.registerReceiver(this, unlockReceiver, filter, ContextCompat.RECEIVER_NOT_EXPORTED)
        receiverRegistered = true
    }

    private fun isKeyguardLocked(): Boolean = getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == true

    private fun isInteractive(): Boolean = getSystemService(PowerManager::class.java)?.isInteractive != false

    companion object {
        internal var testHost: LockedGuidanceHost? = null

        fun createIntent(context: Context): Intent =
            Intent(context, LockedGuidanceActivity::class.java).apply {
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
    }
}
