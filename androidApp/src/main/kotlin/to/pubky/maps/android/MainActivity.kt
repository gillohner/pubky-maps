package to.pubky.maps.android

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.App
import to.pubky.maps.AppInfo
import to.pubky.maps.BuildConfig
import to.pubky.maps.IncomingActivityIntent
import to.pubky.maps.android.links.AndroidInstalledApps
import to.pubky.maps.android.links.IncomingIntent
import to.pubky.maps.android.links.incoming
import to.pubky.maps.android.links.openInApp
import to.pubky.maps.android.links.shareText
import to.pubky.maps.android.photos.AndroidPhotoInput
import to.pubky.maps.android.tracks.shareFile
import to.pubky.maps.links.AppLinks
import to.pubky.maps.tracks.AppTracks
import to.pubky.maps.ui.SystemBarScrimDark
import to.pubky.maps.ui.SystemBarScrimLight
import to.pubky.maps.write.WriteUi

internal const val MAX_PENDING_ACTIVITY_INTENTS = 8

/**
 * Bounded queue for incoming [MainActivity] intents so events delivered before or during
 * configuration-change recreation survive until an active collector actually receives them.
 *
 * Unlike a `Channel`, items stay queued until [take] consumes them synchronously on the active
 * collector, so cancelling a suspended collector between delivery and dispatch never drops an
 * item in flight.
 */
internal class PendingIntentQueue<T>(
    private val maxSize: Int = MAX_PENDING_ACTIVITY_INTENTS,
) {
    init {
        require(maxSize > 0)
    }

    private val lock = Any()
    private val items = ArrayDeque<T>()
    private val _pending: MutableStateFlow<Int> = MutableStateFlow(0)

    val pending: StateFlow<Int> = _pending.asStateFlow()

    fun send(
        value: T,
        replaceMatching: ((T) -> Boolean)? = null,
    ) {
        synchronized(lock) {
            if (replaceMatching != null) {
                items.removeAll(replaceMatching)
            }
            while (items.size >= maxSize) {
                items.removeFirst()
            }
            items.addLast(value)
        }
        _pending.update { it + 1 }
    }

    fun take(): T? =
        synchronized(lock) {
            if (items.isEmpty()) null else items.removeFirst()
        }

    fun clear() {
        synchronized(lock) {
            items.clear()
        }
    }

    fun size(): Int = synchronized(lock) { items.size }

    fun asFlow(): Flow<T> =
        flow {
            pending.collect {
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val next = take() ?: break
                    emit(next)
                }
            }
        }
}

/**
 * Process-scoped ordered queue for incoming map links, GPX files, and guidance notification taps
 * so events survive recreation of [MainActivity] (configuration change, or a destroy by the system
 * with saved state), stay bounded, and clear when the last map activity finishes for good or a new
 * task starts.
 */
internal class PendingActivityIntents(
    maxSize: Int = MAX_PENDING_ACTIVITY_INTENTS,
) {
    private val lock = Any()
    private val activeActivities = HashSet<Any>()
    private val queue = PendingIntentQueue<IncomingActivityIntent>(maxSize = maxSize)

    val events: Flow<IncomingActivityIntent> = queue.asFlow()

    fun sendLink(text: String) {
        queue.send(IncomingActivityIntent.Link(text))
    }

    fun sendTrack(uri: String) {
        queue.send(IncomingActivityIntent.Track(uri))
    }

    fun sendOpenMapFromNotification() {
        queue.send(IncomingActivityIntent.OpenMapFromNotification) {
            it is IncomingActivityIntent.OpenMapFromNotification
        }
    }

    /**
     * A map activity created without saved state while no other one is open starts a new task (for
     * example after the user removed the old one from recents): links that waited
     * for the old task's screen are dropped, so a later start never opens them. A [restored] activity
     * (rotation, a destroy by the system to free memory) keeps them; it skips its own intent.
     */
    fun activityCreated(
        activity: Any,
        restored: Boolean,
    ) {
        val clearQueue =
            synchronized(lock) {
                val noneOpen = activeActivities.isEmpty()
                activeActivities.add(activity)
                !restored && noneOpen
            }
        if (clearQueue) queue.clear()
    }

    /**
     * Clears the queue when the last map activity [isFinishing] (closed for good), never otherwise: a rotation and
     * a destroy by the system to free memory ("Don't keep activities") both rebuild the activity from
     * its saved state, which skips its own intent, so only this queue still holds a waiting link.
     */
    fun activityDestroyed(
        activity: Any,
        isFinishing: Boolean,
    ) {
        val clearQueue =
            synchronized(lock) {
                val removed = activeActivities.remove(activity)
                isFinishing && removed && activeActivities.isEmpty()
            }
        if (clearQueue) queue.clear()
    }

    fun pendingCount(): Int = queue.size()
}

/** Dependencies resolved by [MainActivity] from [PubkyMapsApplication] (or a test host). */
internal interface MainActivityHost {
    val pendingActivityIntents: PendingActivityIntents

    fun prepareMapRuntime() {}

    fun onStart() {}

    fun onResume() {}

    fun onPause(activity: ComponentActivity) {}

    fun onStop() {}

    fun onDestroy(isChangingConfigurations: Boolean) {}

    fun onRingReturn(url: String) {}

    fun onOsmReturn(url: String) {}

    @Composable
    fun Content(
        appInfo: AppInfo,
        incomingIntents: Flow<IncomingActivityIntent>,
        onMapDrawn: () -> Unit,
        onDarkChange: (Boolean) -> Unit,
    )
}

private class ApplicationMainActivityHost(
    private val app: PubkyMapsApplication,
    private val activity: MainActivity,
    private val loadLicences: suspend () -> String,
) : MainActivityHost {
    override val pendingActivityIntents: PendingActivityIntents get() = app.pendingActivityIntents

    override fun prepareMapRuntime() = app.prepareMapRuntime()

    override fun onStart() {
        app.lockScreenGuidance.onMainStarted()
        app.account.controller.onForeground()
        // Writes, notes, and OSM place edits that waited for a connection are tried again.
        app.writes.flush()
        app.places.notes?.flush()
        app.places.osmEdits?.flush()
    }

    override fun onResume() {
        app.lockScreenGuidance.onMainResumed()
    }

    override fun onPause(activity: ComponentActivity) {
        app.lockScreenGuidance.onMainPaused(activity)
    }

    override fun onStop() {
        app.lockScreenGuidance.onMainStopped()
        app.account.controller.onBackground()
    }

    override fun onDestroy(isChangingConfigurations: Boolean) {
        if (!isChangingConfigurations) {
            app.lockScreenGuidance.onMainStopped(force = true)
        }
    }

    override fun onRingReturn(url: String) {
        app.account.onRingCallback(url)
    }

    override fun onOsmReturn(url: String) {
        app.osmAccount.onCallback(url)
    }

    @Composable
    override fun Content(
        appInfo: AppInfo,
        incomingIntents: Flow<IncomingActivityIntent>,
        onMapDrawn: () -> Unit,
        onDarkChange: (Boolean) -> Unit,
    ) {
        val links =
            remember(activity) {
                AppLinks(
                    mapLinks = app.mapLinks,
                    linkedPlaces = app.linkedPlaces,
                    share = { text -> activity.shareText(text) },
                    installedApps = AndroidInstalledApps(activity),
                    openApp = { action -> activity.openInApp(action) },
                    shareFile = { file -> activity.lifecycleScope.launch { activity.shareFile(file) } },
                )
            }
        val tracks =
            remember(app) {
                AppTracks(app.tracks, app.savedRoutes)
            }
        val voiceQueryInput = rememberAndroidVoiceQueryInput()
        BindGuidanceNotificationPermission(app.guidanceRuntime)
        App(
            appInfo = appInfo,
            settingsRepository = app.settingsRepository,
            loadLicences = loadLicences,
            updates = app.updates,
            account = app.account,
            links = links,
            search = app.search,
            places = app.places,
            writes = WriteUi(app.writes, AndroidPhotoInput),
            offline = app.offlineMaps,
            regions = app.regions,
            onMapDrawn = onMapDrawn,
            lastMapView = app.lastMapView,
            lastRoute = app.lastRoute,
            onDarkChange = onDarkChange,
            tracks = tracks,
            onMapRenderStats = benchmarkMapRenderStats(activity),
            voiceQueryInput = voiceQueryInput,
            osmAccount = app.osmAccount,
            guidanceBackground = app.guidanceRuntime,
            incomingIntents = incomingIntents,
            onMapDestinationChange = app.lockScreenGuidance::onMapDestinationChanged,
        )
    }
}

class MainActivity : ComponentActivity() {
    private var host: MainActivityHost? = null

    private fun resolvedHost(): MainActivityHost =
        host
            ?: ApplicationMainActivityHost(application as PubkyMapsApplication, this, ::readLicences).also {
                host = it
            }

    override fun onCreate(savedInstanceState: Bundle?) {
        val activeHost =
            testHost
                ?: ApplicationMainActivityHost(application as PubkyMapsApplication, this, ::readLicences)
        host = activeHost
        // Before anything else, so MapLibre's native library loads while the activity is set up.
        activeHost.prepareMapRuntime()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appInfo = AppInfo(versionName = BuildConfig.VERSION_NAME, versionCode = BuildConfig.VERSION_CODE.toLong())
        val pendingIntents = activeHost.pendingActivityIntents
        // Before this start's own intent is queued, so that one is kept.
        pendingIntents.activityCreated(this, restored = savedInstanceState != null)
        // A recreated activity (rotation) gets the intent it was started with again: handle it once,
        // except a guidance notification tap while restored in another screen.
        handleCreateIntent(
            intent = intent,
            hasSavedState = savedInstanceState != null,
            onGuidanceOpen = pendingIntents::sendOpenMapFromNotification,
            onOtherIntent = ::handleIncomingIntent,
        )
        setContent {
            activeHost.Content(
                appInfo = appInfo,
                incomingIntents = pendingIntents.events,
                onMapDrawn = ::reportMapDrawn,
                onDarkChange = ::setSystemBars,
            )
        }
    }

    /**
     * The status and navigation bars' icons light on a [dark] app, dark on a light one. The app's theme
     * can differ from the phone's (Settings > Theme), which enableEdgeToEdge's default follows. The
     * scrims are enableEdgeToEdge's own, behind the navigation bar of 3-button navigation.
     */
    private fun setSystemBars(dark: Boolean) = applyAppSystemBars(dark)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    // Ring's approval is awaited only while the app is on screen (Android cuts a backgrounded app's
    // network); the core keeps an approval that arrives meanwhile.
    override fun onStart() {
        super.onStart()
        resolvedHost().onStart()
    }

    override fun onResume() {
        super.onResume()
        resolvedHost().onResume()
    }

    override fun onPause() {
        resolvedHost().onPause(this)
        super.onPause()
    }

    override fun onStop() {
        resolvedHost().onStop()
        super.onStop()
    }

    override fun onDestroy() {
        val activeHost = resolvedHost()
        activeHost.pendingActivityIntents.activityDestroyed(this, isFinishing)
        activeHost.onDestroy(isChangingConfigurations)
        super.onDestroy()
    }

    /** Pubky Ring's return link, a map link another app sent (a link or shared text), or a GPX file. */
    private fun handleIntent(intent: Intent?) {
        val activeHost = resolvedHost()
        if (dispatchGuidanceNotificationIntent(intent, activeHost.pendingActivityIntents::sendOpenMapFromNotification)) {
            intent?.action = null
            return
        }
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val activeHost = resolvedHost()
        when (val incoming = intent?.incoming()) {
            is IncomingIntent.RingReturn -> {
                activeHost.onRingReturn(incoming.url)
            }

            is IncomingIntent.OsmReturn -> {
                activeHost.onOsmReturn(incoming.url)
            }

            is IncomingIntent.MapLink -> {
                activeHost.pendingActivityIntents.sendLink(incoming.text)
            }

            is IncomingIntent.TrackFile -> {
                activeHost.pendingActivityIntents.sendTrack(incoming.uri)
            }

            null -> {}
        }
    }

    private suspend fun readLicences(): String = withContext(Dispatchers.IO) { readLicenceList(resources) }

    internal companion object {
        internal var testHost: MainActivityHost? = null
    }
}

/** Routes notification taps targeting active guidance back to the map screen. */
internal fun dispatchGuidanceNotificationIntent(
    intent: Intent?,
    openMap: () -> Unit,
): Boolean {
    if (intent?.action != GuidanceService.ACTION_OPEN_GUIDANCE) return false
    openMap()
    return true
}

/** Handles initial launch intents and still honors guidance notification taps when recreated from saved state. */
internal fun handleCreateIntent(
    intent: Intent?,
    hasSavedState: Boolean,
    onGuidanceOpen: () -> Unit,
    onOtherIntent: (Intent?) -> Unit,
) {
    if (dispatchGuidanceNotificationIntent(intent, onGuidanceOpen)) {
        intent?.action = null
        return
    }
    if (!hasSavedState) onOtherIntent(intent)
}

/**
 * Sets the system status and navigation bar icon appearance and scrims for the app's active [dark]
 * theme, independent of the phone's night-mode setting.
 */
internal fun ComponentActivity.applyAppSystemBars(dark: Boolean) {
    enableEdgeToEdge(
        statusBarStyle = SystemBarStyle.auto(Color.TRANSPARENT, Color.TRANSPARENT) { dark },
        navigationBarStyle = SystemBarStyle.auto(SystemBarScrimLight.toArgb(), SystemBarScrimDark.toArgb()) { dark },
    )
}
