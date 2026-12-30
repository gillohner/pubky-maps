package to.pubky.maps.android

import android.content.Intent
import android.graphics.Color
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.ui.graphics.toArgb
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.App
import to.pubky.maps.AppInfo
import to.pubky.maps.BuildConfig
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

class MainActivity : ComponentActivity() {
    private val app get() = application as PubkyMapsApplication

    /** Map links other apps sent, until the app's navigation takes them. */
    private val incomingLinks = Channel<String>(Channel.BUFFERED)

    /** GPX files other apps opened or shared (their uris), until the app's navigation takes them. */
    private val incomingTracks = Channel<String>(Channel.BUFFERED)

    /** Notification tap while navigating returns to the map screen when another screen is open. */
    private val openMapFromNotification = Channel<Unit>(Channel.BUFFERED)

    override fun onCreate(savedInstanceState: Bundle?) {
        // Before anything else, so MapLibre's native library loads while the activity is set up.
        app.prepareMapRuntime()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        val appInfo = AppInfo(versionName = BuildConfig.VERSION_NAME, versionCode = BuildConfig.VERSION_CODE.toLong())
        // A recreated activity (rotation) gets the intent it was started with again: handle it once,
        // except a guidance notification tap while restored in another screen.
        handleCreateIntent(
            intent = intent,
            hasSavedState = savedInstanceState != null,
            onGuidanceOpen = { openMapFromNotification.trySend(Unit) },
            onOtherIntent = { handleIncomingIntent(it) },
        )
        val links =
            AppLinks(
                mapLinks = app.mapLinks,
                linkedPlaces = app.linkedPlaces,
                incoming = incomingLinks.receiveAsFlow(),
                share = { text -> shareText(text) },
                installedApps = AndroidInstalledApps(this),
                openApp = { action -> openInApp(action) },
                shareFile = { file -> lifecycleScope.launch { shareFile(file) } },
            )
        setContent {
            val voiceQueryInput = rememberAndroidVoiceQueryInput()
            BindGuidanceNotificationPermission(app.guidanceRuntime)
            App(
                appInfo = appInfo,
                settingsRepository = app.settingsRepository,
                loadLicences = ::readLicences,
                updates = app.updates,
                account = app.account,
                links = links,
                search = app.search,
                places = app.places,
                writes = WriteUi(app.writes, AndroidPhotoInput),
                offline = app.offlineMaps,
                regions = app.regions,
                onMapDrawn = ::reportMapDrawn,
                lastMapView = app.lastMapView,
                lastRoute = app.lastRoute,
                onDarkChange = ::setSystemBars,
                tracks = AppTracks(app.tracks, incomingTracks.receiveAsFlow(), app.savedRoutes),
                onMapRenderStats = benchmarkMapRenderStats(this),
                voiceQueryInput = voiceQueryInput,
                osmAccount = app.osmAccount,
                guidanceBackground = app.guidanceRuntime,
                openMapFromNotification = openMapFromNotification.receiveAsFlow(),
                onMapDestinationChange = app.lockScreenGuidance::onMapDestinationChanged,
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
        app.lockScreenGuidance.onMainStarted()
        app.account.controller.onForeground()
        // Writes, notes, and OSM place edits that waited for a connection are tried again.
        app.writes.flush()
        app.places.notes?.flush()
        app.places.osmEdits?.flush()
    }

    override fun onResume() {
        super.onResume()
        app.lockScreenGuidance.onMainResumed()
    }

    override fun onPause() {
        app.lockScreenGuidance.onMainPaused(this)
        super.onPause()
    }

    override fun onStop() {
        app.lockScreenGuidance.onMainStopped()
        app.account.controller.onBackground()
        super.onStop()
    }

    override fun onDestroy() {
        if (!isChangingConfigurations) {
            app.lockScreenGuidance.onMainStopped(force = true)
        }
        super.onDestroy()
    }

    /** Pubky Ring's return link, a map link another app sent (a link or shared text), or a GPX file. */
    private fun handleIntent(intent: Intent?) {
        if (dispatchGuidanceNotificationIntent(intent) { openMapFromNotification.trySend(Unit) }) {
            intent?.action = null
            return
        }
        handleIncomingIntent(intent)
    }

    private fun handleIncomingIntent(intent: Intent?) {
        when (val incoming = intent?.incoming()) {
            is IncomingIntent.RingReturn -> {
                app.account.onRingCallback(incoming.url)
            }

            is IncomingIntent.OsmReturn -> {
                app.osmAccount.onCallback(incoming.url)
            }

            is IncomingIntent.MapLink -> {
                incomingLinks.trySend(incoming.text)
            }

            is IncomingIntent.TrackFile -> {
                incomingTracks.trySend(incoming.uri)
            }

            null -> {}
        }
    }

    private suspend fun readLicences(): String = withContext(Dispatchers.IO) { readLicenceList(resources) }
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
