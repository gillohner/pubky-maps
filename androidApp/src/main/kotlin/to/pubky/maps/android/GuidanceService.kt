package to.pubky.maps.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.IBinder
import android.os.Looper
import android.os.SystemClock
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.datetime.TimeZone
import to.pubky.maps.R
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.config.phoneDistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.guidanceAccuracyMeters
import to.pubky.maps.routing.AndroidSpeaker
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceBackground
import to.pubky.maps.routing.GuidanceNotificationContent
import to.pubky.maps.routing.guidanceNotificationContent
import to.pubky.maps.routing.hasArrived
import to.pubky.maps.routing.processGuidancePrompt
import to.pubky.maps.routing.resolvedPlaceName
import java.io.File
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Process-scoped coordinator bridging Compose UI, [DirectionsController], notification permission
 * on first Start, and [GuidanceService].
 */
class AndroidGuidanceRuntime(
    private val application: Application,
    val directions: DirectionsController,
    val settings: SettingsRepository,
    private val mainScope: CoroutineScope,
    private val ioScope: CoroutineScope,
    private val startService: (Context) -> Boolean = { GuidanceService.start(it) },
) : GuidanceBackground {
    private val askedFile = File(application.noBackupFilesDir, "guidance-notifications-asked")

    @Volatile
    private var notificationsAsked: Boolean = false

    @Volatile
    private var notificationsPromptPending: Boolean = false

    private val _locationActive = MutableStateFlow(false)
    override val locationActive: StateFlow<Boolean> = _locationActive.asStateFlow()

    private val _speechOwned = MutableStateFlow(false)
    override val speechOwned: StateFlow<Boolean> = _speechOwned.asStateFlow()

    private val _speakerAvailable = MutableStateFlow<Boolean?>(null)
    override val speakerAvailable: StateFlow<Boolean?> = _speakerAvailable.asStateFlow()

    private var permissionRequester: ((onResult: () -> Unit) -> Unit)? = null
    private var pendingStartReady: (() -> Unit)? = null
    private var watching = false
    private var serviceStartedForSession = false

    fun start() {
        if (watching) return
        watching = true
        ioScope.launch {
            if (runCatching { askedFile.exists() }.getOrDefault(false)) {
                notificationsAsked = true
            }
        }
        mainScope.launch {
            directions.directions.collect { d ->
                if (d != null && d.guiding && !d.hasArrived) {
                    if (!serviceStartedForSession && hasAnyLocationPermission(application)) {
                        val started = startService(application)
                        serviceStartedForSession = started
                        _speechOwned.value = started
                    }
                } else if (d == null || !d.guiding) {
                    serviceStartedForSession = false
                    _locationActive.value = false
                    _speechOwned.value = false
                    _speakerAvailable.value = null
                }
            }
        }
    }

    internal fun bindPermissionRequester(requester: ((onResult: () -> Unit) -> Unit)?) {
        permissionRequester = requester
    }

    internal fun setLocationActive(active: Boolean) {
        _locationActive.value = active
    }

    internal fun setSpeakerAvailable(available: Boolean?) {
        _speakerAvailable.value = available
    }

    internal fun onServiceStopped() {
        _locationActive.value = false
        _speechOwned.value = false
        _speakerAvailable.value = null
        serviceStartedForSession = false
    }

    internal fun completePermissionRequest() {
        notificationsPromptPending = false
        val onReady = pendingStartReady ?: return
        pendingStartReady = null
        if (watching && hasAnyLocationPermission(application)) {
            _speechOwned.value = true
        }
        onReady()
    }

    override fun prepareStart(onReady: () -> Unit) {
        if (notificationsPromptPending) return
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            notificationsAsked ||
            ContextCompat.checkSelfPermission(application, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED
        ) {
            if (watching && hasAnyLocationPermission(application)) {
                _speechOwned.value = true
            }
            onReady()
            return
        }
        notificationsAsked = true
        ioScope.launch { runCatching { askedFile.writeText("1") } }
        val requester = permissionRequester
        if (requester != null) {
            notificationsPromptPending = true
            pendingStartReady = onReady
            requester(::completePermissionRequest)
        } else {
            if (watching && hasAnyLocationPermission(application)) {
                _speechOwned.value = true
            }
            onReady()
        }
    }
}

/**
 * Registers an Activity-scoped `POST_NOTIFICATIONS` permission launcher with [runtime] while
 * [MainActivity] is composed so first-Start asks once and runs guidance whether allowed or denied.
 */
@Composable
internal fun BindGuidanceNotificationPermission(runtime: AndroidGuidanceRuntime) {
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            runtime.completePermissionRequest()
        }
    DisposableEffect(runtime, launcher) {
        runtime.bindPermissionRequester { complete ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }.onFailure { complete() }
            } else {
                complete()
            }
        }
        onDispose { runtime.bindPermissionRequester(null) }
    }
}

/**
 * Keeps location updates, voice prompts, and an ongoing navigation notification active from Start
 * until End, arrival, or app swipe-away, without background location permission.
 */
class GuidanceService : Service() {
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var runJob: Job? = null
    private var tickerJob: Job? = null
    private var locationMonitor: GuidanceLocationMonitor? = null
    private var speaker: AndroidSpeaker? = null
    private val speakerReady = MutableStateFlow<Boolean?>(null)
    private var lastNotification: GuidanceNotificationContent? = null
    private var lastVoiceEnabled: Boolean? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
    }

    override fun onStartCommand(
        intent: Intent?,
        flags: Int,
        startId: Int,
    ): Int {
        val runtime = resolveRuntime(application)
        if (runtime == null) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (intent?.action == ACTION_END) {
            runtime.directions.endGuidance()
            stopCleanly(runtime)
            return START_NOT_STICKY
        }
        val current = runtime.directions.directions.value
        val initialContent =
            current?.let { contentFor(it, runtime) }
                ?: GuidanceNotificationContent("Turn-by-turn guidance", "")
        val startedForeground = enterForeground(buildNotification(this, initialContent))
        if (!startedForeground) {
            stopCleanly(runtime)
            return START_NOT_STICKY
        }
        lastNotification = initialContent
        if (current == null || !current.guiding || current.hasArrived) {
            stopCleanly(runtime)
            return START_NOT_STICKY
        }
        ensureRunning(runtime)
        return START_NOT_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        val runtime = resolveRuntime(application)
        runtime?.directions?.endGuidance()
        stopCleanly(runtime)
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        val runtime = resolveRuntime(application)
        cleanupSession(runtime)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureRunning(runtime: AndroidGuidanceRuntime) {
        if (runJob != null) return
        ensureLocationActive(runtime)
        if (speaker == null) {
            speaker =
                AndroidSpeaker(
                    applicationContext,
                    onUnavailable = {
                        speakerReady.value = false
                        runtime.setSpeakerAvailable(false)
                    },
                    onReady = {
                        speakerReady.value = true
                        runtime.setSpeakerAvailable(true)
                    },
                )
        }
        runJob =
            serviceScope.launch {
                combine(
                    runtime.directions.directions,
                    runtime.settings.settings,
                    speakerReady,
                ) { directions, settings, ready ->
                    Triple(directions, settings, ready)
                }.collectLatest { (directions, settings, ready) ->
                    val effectiveSettings = settings ?: AppSettings()
                    val voice = effectiveSettings.voiceGuidance
                    val unit = effectiveSettings.distance.resolve(phoneDistanceUnit())
                    if (lastVoiceEnabled == true && !voice) {
                        speaker?.stop()
                    }
                    lastVoiceEnabled = voice
                    val activeSpeaker = speaker?.takeIf { ready == true }
                    processGuidancePrompt(
                        directions = directions,
                        prompts = runtime.directions.voicePrompts,
                        speaker = activeSpeaker,
                        voice = voice,
                        distanceUnit = unit,
                    )
                    if (directions == null || !directions.guiding) {
                        stopCleanly(runtime)
                        return@collectLatest
                    }
                    if (directions.hasArrived) {
                        stopLocationUpdates(runtime)
                        if (voice && ready != false) {
                            if (ready == null) {
                                withTimeoutOrNull(SPEAKER_INIT_WAIT_MS) { speakerReady.first { it != null } }
                                val initializedSpeaker = speaker?.takeIf { speakerReady.value == true }
                                if (initializedSpeaker != null) {
                                    processGuidancePrompt(
                                        directions = runtime.directions.directions.value,
                                        prompts = runtime.directions.voicePrompts,
                                        speaker = initializedSpeaker,
                                        voice = voice,
                                        distanceUnit = unit,
                                    )
                                }
                            }
                            speaker?.awaitIdle(ARRIVAL_SPEECH_WAIT_MS)
                        }
                        val latest = runtime.directions.directions.value
                        if (latest == null || !latest.guiding || latest.hasArrived) {
                            stopCleanly(runtime)
                        }
                        return@collectLatest
                    }
                    ensureLocationActive(runtime)
                    val content = contentFor(directions, runtime, effectiveSettings)
                    updateNotificationIfChanged(content)
                }
            }
        tickerJob =
            serviceScope.launch {
                while (isActive) {
                    delay(NOTIFICATION_TICK_MS)
                    val directions = runtime.directions.directions.value ?: continue
                    if (!directions.guiding || directions.hasArrived) continue
                    val settings = runtime.settings.settings.value ?: AppSettings()
                    updateNotificationIfChanged(contentFor(directions, runtime, settings))
                }
            }
    }

    private fun ensureLocationActive(runtime: AndroidGuidanceRuntime) {
        if (locationMonitor != null) return
        val monitor =
            GuidanceLocationMonitor(applicationContext) { pt, accuracy, measuredAt ->
                runtime.directions.guide(pt, accuracy, measuredAt)
            }
        val registered = monitor.start()
        if (registered) {
            locationMonitor = monitor
        }
        runtime.setLocationActive(registered)
    }

    private fun stopLocationUpdates(runtime: AndroidGuidanceRuntime?) {
        locationMonitor?.stop()
        locationMonitor = null
        runtime?.setLocationActive(false)
    }

    private fun updateNotificationIfChanged(content: GuidanceNotificationContent) {
        if (content == lastNotification) return
        lastNotification = content
        getSystemService(NotificationManager::class.java)?.notify(
            NOTIFICATION_ID,
            buildNotification(this, content),
        )
    }

    private fun enterForeground(notification: Notification): Boolean =
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
            } else {
                startForeground(NOTIFICATION_ID, notification)
            }
            true
        } catch (_: SecurityException) {
            false
        }

    private fun cleanupSession(runtime: AndroidGuidanceRuntime?) {
        runJob?.cancel()
        runJob = null
        tickerJob?.cancel()
        tickerJob = null
        stopLocationUpdates(runtime)
        speaker?.shutdown()
        speaker = null
        speakerReady.value = null
        lastNotification = null
        lastVoiceEnabled = null
        runtime?.onServiceStopped()
        stopForeground(STOP_FOREGROUND_REMOVE)
        getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
    }

    private fun stopCleanly(runtime: AndroidGuidanceRuntime?) {
        cleanupSession(runtime)
        stopSelf()
    }

    private fun contentFor(
        directions: Directions,
        runtime: AndroidGuidanceRuntime,
        settings: AppSettings = runtime.settings.settings.value ?: AppSettings(),
    ): GuidanceNotificationContent {
        val unit = settings.distance.resolve(phoneDistanceUnit())
        return guidanceNotificationContent(
            directions = directions,
            placeName = directions.resolvedPlaceName(),
            now = Clock.System.now(),
            unit = unit,
            phoneZone = TimeZone.currentSystemDefault(),
        ) ?: GuidanceNotificationContent("Turn-by-turn guidance", directions.resolvedPlaceName())
    }

    companion object {
        internal var testRuntime: AndroidGuidanceRuntime? = null
        internal const val CHANNEL_ID = "guidance"
        internal const val NOTIFICATION_ID = 1001
        internal const val ACTION_START = "to.pubky.maps.android.guidance.START"
        internal const val ACTION_END = "to.pubky.maps.android.guidance.END"
        internal const val ACTION_OPEN_GUIDANCE = "to.pubky.maps.android.guidance.OPEN"
        private const val REQUEST_OPEN = 1001
        private const val REQUEST_END = 1002
        private const val NOTIFICATION_TICK_MS = 15_000L
        private const val SPEAKER_INIT_WAIT_MS = 1_500L
        private const val ARRIVAL_SPEECH_WAIT_MS = 8_000L

        private fun resolveRuntime(application: Application): AndroidGuidanceRuntime? =
            testRuntime ?: (application as? PubkyMapsApplication)?.guidanceRuntime

        internal fun start(context: Context): Boolean =
            try {
                ContextCompat.startForegroundService(
                    context,
                    Intent(context, GuidanceService::class.java).setAction(ACTION_START),
                )
                true
            } catch (_: IllegalStateException) {
                false
            } catch (_: SecurityException) {
                false
            }

        internal fun ensureChannel(context: Context) {
            val manager = context.getSystemService(NotificationManager::class.java) ?: return
            val existing = manager.getNotificationChannel(CHANNEL_ID)
            if (existing != null) return
            val channel =
                NotificationChannel(CHANNEL_ID, "Navigation", NotificationManager.IMPORTANCE_LOW).apply {
                    description = "Ongoing turn-by-turn guidance while navigating"
                    setShowBadge(false)
                    setSound(null, null)
                    enableVibration(false)
                }
            manager.createNotificationChannel(channel)
        }

        internal fun buildNotification(
            context: Context,
            content: GuidanceNotificationContent,
        ): Notification {
            val openIntent =
                Intent(context, MainActivity::class.java).apply {
                    action = ACTION_OPEN_GUIDANCE
                    flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
                }
            val openPending =
                PendingIntent.getActivity(
                    context,
                    REQUEST_OPEN,
                    openIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val endIntent = Intent(context, GuidanceService::class.java).setAction(ACTION_END)
            val endPending =
                PendingIntent.getService(
                    context,
                    REQUEST_END,
                    endIntent,
                    PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
                )
            val endAction = Notification.Action.Builder(null, "End", endPending).build()
            return Notification
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_guidance_notification)
                .setContentTitle(content.title)
                .setContentText(content.body)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_NAVIGATION)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .setLocalOnly(true)
                .addAction(endAction)
                .build()
        }
    }
}

internal fun hasFineLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun hasCoarseLocationPermission(context: Context): Boolean =
    ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

internal fun hasAnyLocationPermission(context: Context): Boolean =
    hasFineLocationPermission(context) || hasCoarseLocationPermission(context)

/** Converts an Android [Location] into a guidance fix, ignoring non-finite or out-of-range coordinates. */
internal fun locationToGuidanceFix(location: Location): Triple<GeoPoint, Double?, Instant>? {
    val lat = location.latitude
    val lon = location.longitude
    if (!lat.isFinite() || !lon.isFinite() || lat !in -90.0..90.0 || lon !in -180.0..180.0) return null
    val accuracy = guidanceAccuracyMeters(if (location.hasAccuracy()) location.accuracy.toDouble() else null)
    val timeMs = location.time.takeIf { it > 0L } ?: System.currentTimeMillis()
    return Triple(GeoPoint(lat, lon), accuracy, Instant.fromEpochMilliseconds(timeMs))
}

/**
 * Listens directly to Android's system [LocationManager] (working on GrapheneOS and AOSP without
 * Google Play Services as well as standard phones) for active guidance, preferring GPS when fine
 * location is granted and falling back to fused/network providers when only coarse access is held.
 */
internal class GuidanceLocationMonitor(
    private val context: Context,
    private val onFix: (GeoPoint, Double?, Instant) -> Unit,
) {
    private val locationManager = context.getSystemService(LocationManager::class.java)
    private var gpsListener: LocationListener? = null
    private var fallbackListener: LocationListener? = null
    private var lastGpsFixElapsedMs: Long = 0L

    @SuppressLint("MissingPermission")
    fun start(): Boolean {
        val manager = locationManager ?: return false
        val hasFine = hasFineLocationPermission(context)
        val hasCoarse = hasCoarseLocationPermission(context)
        if (!hasFine && !hasCoarse) return false
        val available = runCatching { manager.allProviders }.getOrDefault(emptyList())
        var registered = false
        if (hasFine) {
            if (LocationManager.GPS_PROVIDER in available) {
                val listener =
                    object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            lastGpsFixElapsedMs = SystemClock.elapsedRealtime()
                            locationToGuidanceFix(location)?.let { (pt, acc, ts) -> onFix(pt, acc, ts) }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(
                            provider: String?,
                            status: Int,
                            extras: Bundle?,
                        ) = Unit
                    }
                if (tryRequest(manager, LocationManager.GPS_PROVIDER, listener)) {
                    gpsListener = listener
                    registered = true
                }
            }
            val fallbackCandidates =
                buildList {
                    val preferFused =
                        Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
                            (gpsListener == null || !isProviderEnabled(manager, LocationManager.GPS_PROVIDER))
                    if (preferFused) add(LocationManager.FUSED_PROVIDER)
                    add(LocationManager.NETWORK_PROVIDER)
                    if (!preferFused && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
                }
            val fallbackProvider = pickProvider(manager, available, fallbackCandidates)
            if (fallbackProvider != null) {
                val listener =
                    object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            val gpsAge = SystemClock.elapsedRealtime() - lastGpsFixElapsedMs
                            if (lastGpsFixElapsedMs == 0L || gpsAge > GPS_PREFERENCE_WINDOW_MS) {
                                locationToGuidanceFix(location)?.let { (pt, acc, ts) -> onFix(pt, acc, ts) }
                            }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(
                            provider: String?,
                            status: Int,
                            extras: Bundle?,
                        ) = Unit
                    }
                val minTime = if (gpsListener == null) UPDATE_INTERVAL_MS else FALLBACK_INTERVAL_MS
                val minDist = if (gpsListener == null) 0f else FALLBACK_MIN_DISTANCE_METERS
                if (tryRequest(manager, fallbackProvider, listener, minTime, minDist)) {
                    fallbackListener = listener
                    registered = true
                }
            }
        } else {
            val coarseCandidates =
                buildList {
                    add(LocationManager.NETWORK_PROVIDER)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
                }
            val coarseProvider = pickProvider(manager, available, coarseCandidates)
            if (coarseProvider != null) {
                val listener =
                    object : LocationListener {
                        override fun onLocationChanged(location: Location) {
                            locationToGuidanceFix(location)?.let { (pt, acc, ts) -> onFix(pt, acc, ts) }
                        }

                        @Deprecated("Deprecated in Java")
                        override fun onStatusChanged(
                            provider: String?,
                            status: Int,
                            extras: Bundle?,
                        ) = Unit
                    }
                if (tryRequest(manager, coarseProvider, listener)) {
                    fallbackListener = listener
                    registered = true
                }
            }
        }
        return registered
    }

    fun stop() {
        val manager = locationManager ?: return
        gpsListener?.let { runCatching { manager.removeUpdates(it) } }
        fallbackListener?.let { runCatching { manager.removeUpdates(it) } }
        gpsListener = null
        fallbackListener = null
        lastGpsFixElapsedMs = 0L
    }

    private fun isProviderEnabled(
        manager: LocationManager,
        provider: String,
    ): Boolean = runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)

    private fun pickProvider(
        manager: LocationManager,
        available: List<String>,
        candidates: List<String>,
    ): String? =
        candidates.firstOrNull { it in available && isProviderEnabled(manager, it) }
            ?: candidates.firstOrNull { it in available }

    @SuppressLint("MissingPermission")
    private fun tryRequest(
        manager: LocationManager,
        provider: String,
        listener: LocationListener,
        minTimeMs: Long = UPDATE_INTERVAL_MS,
        minDistanceM: Float = 0f,
    ): Boolean =
        try {
            manager.requestLocationUpdates(provider, minTimeMs, minDistanceM, listener, Looper.getMainLooper())
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalArgumentException) {
            false
        }

    companion object {
        private const val UPDATE_INTERVAL_MS = 1_000L
        private const val FALLBACK_INTERVAL_MS = 5_000L
        private const val FALLBACK_MIN_DISTANCE_METERS = 10f
        private const val GPS_PREFERENCE_WINDOW_MS = 10_000L
    }
}
