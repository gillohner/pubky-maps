package to.pubky.maps.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.ContextWrapper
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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalContext
import androidx.core.content.ContextCompat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.job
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
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.guidanceNotificationContent
import to.pubky.maps.routing.hasArrived
import to.pubky.maps.routing.processGuidancePrompt
import to.pubky.maps.routing.resolvedPlaceName
import java.io.File
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.nanoseconds
import kotlin.time.Instant

/** Asks for POST_NOTIFICATIONS on a screen and calls `onResult` with the answer, whatever it is. */
internal typealias PermissionRequester = (onResult: () -> Unit) -> Unit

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
    /** Whether an activity is visible: [AppForeground.inForeground], registered before any activity starts. */
    private val isAppForeground: StateFlow<Boolean>,
    /** Real time, which runs on in deep sleep. */
    private val nowElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    /** Awake time, which stands still in deep sleep, as `delay()` on the main thread does. */
    private val nowUptimeMs: () -> Long = { SystemClock.uptimeMillis() },
) : GuidanceBackground {
    @Volatile
    private var notificationsAsked: Boolean = false

    @Volatile
    private var notificationsPromptPending: Boolean = false

    private val askedLoad = CompletableDeferred<Unit>()

    private val _locationActive = MutableStateFlow(false)
    override val locationActive: StateFlow<Boolean> = _locationActive.asStateFlow()

    private val _speechOwned = MutableStateFlow(false)
    override val speechOwned: StateFlow<Boolean> = _speechOwned.asStateFlow()

    private val _speakerAvailable = MutableStateFlow<Boolean?>(null)
    override val speakerAvailable: StateFlow<Boolean?> = _speakerAvailable.asStateFlow()

    private var permissionRequester: PermissionRequester? = null
    private var pendingStartReady: (() -> Unit)? = null
    private var promptDispatched = false

    /**
     * The requester whose launcher gets the answer to the open notification question: the screen
     * that showed it, or the restored screen that bound last while it was open (a recreation).
     */
    private var promptOwner: PermissionRequester? = null

    /**
     * The requester that showed the open notification question. Android sends the answer to that
     * screen's activity or to its recreation, never to another one, so when it finishes no answer
     * comes, even after a restored screen took the question over.
     */
    private var promptAsker: PermissionRequester? = null
    private var awaitingRecreatedHost = false
    private var recreationTimeoutJob: Job? = null
    private var handoffStartElapsedMs = 0L
    private var handoffStartUptimeMs = 0L
    private var watching = false
    private var serviceStartedForSession = false
    private var activeSessionToken: Any? = null
    private var foregroundStartBlocked = false

    private fun askedFile(): File = File(application.noBackupFilesDir, "guidance-notifications-asked")

    fun start() {
        if (watching) return
        watching = true
        ioScope.launch {
            try {
                if (runCatching { askedFile().exists() }.getOrDefault(false)) {
                    notificationsAsked = true
                }
            } finally {
                askedLoad.complete(Unit)
            }
        }
        mainScope.launch {
            var wasForeground = isAppForeground.value
            combine(directions.directions, isAppForeground, ::Pair).collect { (d, inForeground) ->
                if (inForeground && !wasForeground) {
                    foregroundStartBlocked = false
                    dropHandoffMissedInSleep()
                }
                if (wasForeground && !inForeground && awaitingRecreatedHost && !promptDispatched) {
                    // The recreated activity stopped before it bound: the user left, or a second
                    // configuration change (fold, unfold) relaunches it again. Wait for the next one.
                    scheduleRecreationTimeout()
                }
                wasForeground = inForeground
                if (d != null && d.guiding && !d.hasArrived) {
                    if (inForeground && !foregroundStartBlocked && !serviceStartedForSession && hasAnyLocationPermission(application)) {
                        serviceStartedForSession = true
                        _speechOwned.value = true
                        val started = startService(application)
                        if (!started) {
                            foregroundStartBlocked = true
                            serviceStartedForSession = false
                            _speechOwned.value = false
                        }
                    }
                } else if (d == null || !d.guiding) {
                    foregroundStartBlocked = false
                    serviceStartedForSession = false
                    _locationActive.value = false
                    _speechOwned.value = false
                    _speakerAvailable.value = null
                }
            }
        }
    }

    /**
     * [restored]: the binding screen's saved state came back (a configuration change, or Android
     * recreating it after closing it for memory), so its launcher gets the answer to a question an
     * earlier activity showed. A fresh one (no saved state) never does: that question's Start is
     * dropped so it cannot block every later Start.
     */
    internal fun bindPermissionRequester(
        restored: Boolean,
        requester: PermissionRequester,
    ) {
        dropHandoffMissedInSleep()
        if (!restored && permissionRequester == null && notificationsPromptPending && promptDispatched) {
            clearPendingStart()
        }
        if (restored && promptDispatched) {
            // Also when the asking screen is still bound: the restored screen is the one that can
            // still get the answer, and only a finish drops the question's Start.
            promptOwner = requester
        }
        permissionRequester = requester
        awaitingRecreatedHost = false
        cancelRecreationTimeout()
        if (notificationsPromptPending && !promptDispatched && (!watching || askedLoad.isCompleted)) {
            val pending = pendingStartReady ?: return
            if (watching && !isAppForeground.value) {
                clearPendingStart()
                return
            }
            if (shouldProceedWithoutPrompt()) {
                clearPendingStart()
                runStartReady(pending)
            } else {
                launchPermissionPrompt(requester)
            }
        }
    }

    /**
     * [preservePending]: the activity is recreated for a configuration change, so a Start not yet
     * asked about waits for it. [answerCanReturn]: the activity is not finishing (also when Android
     * destroys it for memory behind the dialog), so the recreated one gets the answer to a question
     * already on screen and that Start is kept for it; a finishing one never gets an answer.
     *
     * Only the [requester] still bound is unbound: when a newer screen bound before this one was
     * disposed, the requester and any Start it holds are that screen's, and stay. The open question's
     * Start goes with this screen only when no answer can come: it finishes and it showed the
     * question or was the restored screen that held it last.
     */
    internal fun unbindPermissionRequester(
        requester: PermissionRequester,
        preservePending: Boolean = false,
        answerCanReturn: Boolean = preservePending,
    ) {
        if (permissionRequester !== requester) {
            if (!answerCanReturn && (promptOwner === requester || promptAsker === requester)) clearPendingStart()
            forgetGoneRequester(requester)
            return
        }
        permissionRequester = null
        forgetGoneRequester(requester)
        cancelRecreationTimeout()
        awaitingRecreatedHost = preservePending && notificationsPromptPending
        if (!preservePending && notificationsPromptPending && !(answerCanReturn && promptDispatched)) {
            clearPendingStart()
        } else if (watching && awaitingRecreatedHost && !promptDispatched) {
            scheduleRecreationTimeout()
        }
    }

    /**
     * A requester unbinds once, so a gone one is never needed again; holding it would keep its
     * destroyed activity (through the launcher) until the question ends.
     */
    private fun forgetGoneRequester(requester: PermissionRequester) {
        if (promptOwner === requester) promptOwner = null
        if (promptAsker === requester) promptAsker = null
    }

    /**
     * Drops a Start kept for a recreated activity unless the app is visible again
     * [RECREATION_HANDOFF_TIMEOUT_MS] after the old activity went or the recreated one stopped, so a
     * recreated activity that is never shown cannot ask or start guidance at a much later return.
     * A prompt already on screen is kept: its answer still starts guidance.
     */
    private fun scheduleRecreationTimeout() {
        cancelRecreationTimeout()
        handoffStartElapsedMs = nowElapsedMs()
        handoffStartUptimeMs = nowUptimeMs()
        recreationTimeoutJob =
            mainScope.launch {
                delay(RECREATION_HANDOFF_TIMEOUT_MS)
                if (awaitingRecreatedHost && !isAppForeground.value && !promptDispatched) {
                    clearPendingStart()
                }
            }
    }

    /**
     * `delay()` counts uptime, which stands still in deep sleep, so a phone that sleeps inside the
     * handoff window has not run [scheduleRecreationTimeout]'s check when the app is seen again.
     * Called when the app becomes visible and when an activity binds: the window is over in real
     * time while the awake time has not reached it, so the phone slept through its end, hidden,
     * and the kept Start is dropped as the timer would have. A main thread busy past the window
     * (no sleep: both clocks moved on) keeps it; the timer decides.
     */
    private fun dropHandoffMissedInSleep() {
        if (recreationTimeoutJob?.isActive != true || !awaitingRecreatedHost || promptDispatched) return
        val elapsed = nowElapsedMs() - handoffStartElapsedMs
        val awake = nowUptimeMs() - handoffStartUptimeMs
        if (elapsed >= RECREATION_HANDOFF_TIMEOUT_MS && awake < RECREATION_HANDOFF_TIMEOUT_MS) {
            clearPendingStart()
        }
    }

    private fun cancelRecreationTimeout() {
        recreationTimeoutJob?.cancel()
        recreationTimeoutJob = null
    }

    internal fun claimSession(token: Any) {
        activeSessionToken = token
        serviceStartedForSession = true
    }

    internal fun isSessionOwner(token: Any): Boolean = activeSessionToken === token

    internal fun onOwnerRunning(token: Any) {
        if (activeSessionToken === token) {
            _speechOwned.value = true
        }
    }

    internal fun setLocationActive(
        active: Boolean,
        token: Any? = null,
    ) {
        if (token != null && activeSessionToken !== token) return
        _locationActive.value = active
    }

    internal fun setSpeakerAvailable(
        available: Boolean?,
        token: Any? = null,
    ) {
        if (token != null && activeSessionToken !== token) return
        _speakerAvailable.value = available
    }

    internal fun onServiceStopped(token: Any? = null) {
        if (token != null && activeSessionToken !== token) return
        activeSessionToken = null
        _locationActive.value = false
        _speechOwned.value = false
        _speakerAvailable.value = null
        serviceStartedForSession = false
    }

    internal fun onForegroundStartFailed(token: Any) {
        if (activeSessionToken !== token) return
        foregroundStartBlocked = true
        onServiceStopped(token)
    }

    internal fun completePermissionRequest() {
        val onReady = pendingStartReady
        clearPendingStart()
        if (onReady != null) {
            runStartReady(onReady)
        }
    }

    override fun prepareStart(onReady: () -> Unit) {
        if (notificationsPromptPending) return
        if (shouldProceedWithoutPrompt()) {
            runStartReady(onReady)
            return
        }
        if (watching && !askedLoad.isCompleted) {
            notificationsPromptPending = true
            pendingStartReady = onReady
            promptDispatched = false
            mainScope.launch {
                askedLoad.await()
                if (!notificationsPromptPending || pendingStartReady !== onReady || promptDispatched) return@launch
                if (!isAppForeground.value) {
                    if (!awaitingRecreatedHost) {
                        clearPendingStart()
                    }
                    return@launch
                }
                if (shouldProceedWithoutPrompt()) {
                    clearPendingStart()
                    runStartReady(onReady)
                    return@launch
                }
                val requester = permissionRequester
                if (requester != null) {
                    launchPermissionPrompt(requester)
                } else if (!awaitingRecreatedHost) {
                    clearPendingStart()
                    runStartReady(onReady)
                }
            }
            return
        }
        val requester = permissionRequester
        if (requester != null) {
            notificationsPromptPending = true
            pendingStartReady = onReady
            launchPermissionPrompt(requester)
        } else {
            runStartReady(onReady)
        }
    }

    private fun shouldProceedWithoutPrompt(): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            notificationsAsked ||
            ContextCompat.checkSelfPermission(application, Manifest.permission.POST_NOTIFICATIONS) ==
            PackageManager.PERMISSION_GRANTED

    private fun clearPendingStart() {
        notificationsPromptPending = false
        promptDispatched = false
        promptOwner = null
        promptAsker = null
        awaitingRecreatedHost = false
        pendingStartReady = null
        cancelRecreationTimeout()
    }

    private fun launchPermissionPrompt(requester: PermissionRequester) {
        promptDispatched = true
        promptOwner = requester
        promptAsker = requester
        awaitingRecreatedHost = false
        cancelRecreationTimeout()
        notificationsAsked = true
        ioScope.launch { runCatching { askedFile().writeText("1") } }
        requester(::completePermissionRequest)
    }

    private fun runStartReady(onReady: () -> Unit) {
        if (watching && isAppForeground.value && hasAnyLocationPermission(application)) {
            _speechOwned.value = true
        }
        onReady()
        val current = directions.directions.value
        if (current == null || !current.guiding || current.hasArrived) {
            _speechOwned.value = false
        }
    }

    companion object {
        internal const val RECREATION_HANDOFF_TIMEOUT_MS = 2_000L
    }
}

/**
 * Registers an Activity-scoped `POST_NOTIFICATIONS` permission launcher with [runtime] while
 * [MainActivity] is composed so first-Start asks once and runs guidance whether allowed or denied.
 */
@Composable
internal fun BindGuidanceNotificationPermission(runtime: AndroidGuidanceRuntime) {
    val activity = LocalContext.current.findActivity()
    val launcher =
        rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { _ ->
            runtime.completePermissionRequest()
        }
    // Saved with the screen's state like the launcher's key: true only when that state came back,
    // the one case in which an answer to an earlier activity's question reaches this launcher.
    val savedMarker = rememberSaveable { mutableStateOf(false) }
    val restored = remember { Snapshot.withoutReadObservation { savedMarker.value } }
    DisposableEffect(runtime, launcher) {
        savedMarker.value = true
        val requester: PermissionRequester = { complete ->
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching { launcher.launch(Manifest.permission.POST_NOTIFICATIONS) }.onFailure { complete() }
            } else {
                complete()
            }
        }
        runtime.bindPermissionRequester(restored = restored, requester = requester)
        onDispose {
            runtime.unbindPermissionRequester(
                requester = requester,
                preservePending = activity?.isChangingConfigurations == true,
                answerCanReturn = activity?.isFinishing == false,
            )
        }
    }
}

internal tailrec fun Context.findActivity(): Activity? =
    when (this) {
        is Activity -> this
        is ContextWrapper -> baseContext?.findActivity()
        else -> null
    }

/**
 * Keeps location updates, voice prompts, and an ongoing navigation notification active from Start
 * until End, arrival, or app swipe-away, without background location permission.
 */
class GuidanceService : Service() {
    private val serviceScope by lazy { CoroutineScope(SupervisorJob() + (serviceDispatcher ?: Dispatchers.Main.immediate)) }
    private var runJob: Job? = null
    private var tickerJob: Job? = null
    private var arrivalStopJob: Job? = null
    private var activeSessionToken: Any? = null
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
        val existingToken = activeSessionToken?.takeIf { runJob != null && runtime.isSessionOwner(it) }
        val token =
            existingToken ?: Any().also {
                activeSessionToken = it
                runtime.claimSession(it)
            }
        val startedForeground = enterForeground(buildNotification(this, initialContent))
        if (!startedForeground) {
            val failedToken = activeSessionToken
            activeSessionToken = null
            if (failedToken != null) runtime.onForegroundStartFailed(failedToken)
            cleanupSession(runtime, null)
            stopSelf()
            return START_NOT_STICKY
        }
        lastNotification = initialContent
        if (current == null || !current.guiding || current.hasArrived) {
            stopCleanly(runtime)
            return START_NOT_STICKY
        }
        ensureRunning(runtime, token)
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
        val token = activeSessionToken
        activeSessionToken = null
        cleanupSession(runtime, token)
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureRunning(
        runtime: AndroidGuidanceRuntime,
        token: Any,
    ) {
        runtime.onOwnerRunning(token)
        if (runJob != null) return
        ensureLocationActive(runtime, token)
        if (speaker == null) {
            speaker =
                AndroidSpeaker(
                    applicationContext,
                    onUnavailable = {
                        speakerReady.value = false
                        runtime.setSpeakerAvailable(false, token)
                    },
                    onReady = {
                        speakerReady.value = true
                        runtime.setSpeakerAvailable(true, token)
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
                }.collect { (directions, settings, ready) ->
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
                        return@collect
                    }
                    if (directions.hasArrived) {
                        stopLocationUpdates(runtime, token)
                        if (arrivalStopJob == null) {
                            arrivalStopJob = launchArrivalStop(runtime, effectiveSettings)
                        }
                        return@collect
                    }
                    arrivalStopJob?.cancel()
                    arrivalStopJob = null
                    ensureLocationActive(runtime, token)
                    val content = contentFor(directions, runtime, effectiveSettings)
                    updateNotificationIfChanged(content)
                }
            }
        tickerJob =
            serviceScope.launch {
                while (isActive) {
                    val activeMode =
                        runtime.directions.directions.value
                            ?.mode
                    val tickMs = if (activeMode == TravelMode.Transit || activeMode == null) NOTIFICATION_TICK_MS else ROAD_TICK_MS
                    delay(tickMs)
                    val directions = runtime.directions.directions.value ?: continue
                    if (!directions.guiding || directions.hasArrived) continue
                    if (directions.mode == TravelMode.Transit) {
                        runtime.directions.tickTransit()
                    } else {
                        val monitor = locationMonitor
                        val available = monitor?.isLocationAvailable() ?: isGuidanceLocationAvailable(applicationContext)
                        if (!available) {
                            runtime.directions.stopEstimation()
                        } else if (monitor != null) {
                            runtime.directions.tickGuidance()
                        }
                    }
                    val current = runtime.directions.directions.value ?: continue
                    if (!current.guiding || current.hasArrived) continue
                    val settings = runtime.settings.settings.value ?: AppSettings()
                    updateNotificationIfChanged(contentFor(current, runtime, settings))
                }
            }
    }

    private fun launchArrivalStop(
        runtime: AndroidGuidanceRuntime,
        fallbackSettings: AppSettings,
    ): Job =
        serviceScope.launch {
            try {
                val initialVoice = (runtime.settings.settings.value ?: fallbackSettings).voiceGuidance
                if (initialVoice && speakerReady.value != false) {
                    if (speakerReady.value == null) {
                        withTimeoutOrNull(SPEAKER_INIT_WAIT_MS) { speakerReady.first { it != null } }
                        val latestSettings = runtime.settings.settings.value ?: fallbackSettings
                        val initializedSpeaker = speaker?.takeIf { speakerReady.value == true }
                        if (initializedSpeaker != null && latestSettings.voiceGuidance) {
                            processGuidancePrompt(
                                directions = runtime.directions.directions.value,
                                prompts = runtime.directions.voicePrompts,
                                speaker = initializedSpeaker,
                                voice = latestSettings.voiceGuidance,
                                distanceUnit = latestSettings.distance.resolve(phoneDistanceUnit()),
                            )
                        }
                    }
                    speaker?.awaitIdle(ARRIVAL_SPEECH_WAIT_MS)
                }
                val latest = runtime.directions.directions.value
                if (latest == null || !latest.guiding || latest.hasArrived) {
                    stopCleanly(runtime)
                }
            } finally {
                if (arrivalStopJob === coroutineContext.job) {
                    arrivalStopJob = null
                }
            }
        }

    private fun ensureLocationActive(
        runtime: AndroidGuidanceRuntime,
        token: Any,
    ) {
        if (locationMonitor != null) return
        val monitor =
            GuidanceLocationMonitor(
                context = applicationContext,
                requestUpdates =
                    requestLocationUpdatesForTest
                        ?: { manager, provider, minTimeMs, minDistanceM, listener ->
                            @SuppressLint("MissingPermission")
                            manager.requestLocationUpdates(provider, minTimeMs, minDistanceM, listener, Looper.getMainLooper())
                        },
                onAvailabilityChanged = { available ->
                    if (!available) {
                        runtime.directions.stopEstimation()
                        val current = runtime.directions.directions.value
                        if (current != null && current.guiding && !current.hasArrived) {
                            val settings = runtime.settings.settings.value ?: AppSettings()
                            updateNotificationIfChanged(contentFor(current, runtime, settings))
                        }
                    }
                },
            ) { pt, accuracy, measuredAt, age ->
                runtime.directions.guide(pt, accuracy, measuredAt, age)
            }
        val registered = monitor.start()
        if (registered) {
            locationMonitor = monitor
        }
        runtime.setLocationActive(registered, token)
    }

    private fun stopLocationUpdates(
        runtime: AndroidGuidanceRuntime?,
        token: Any?,
    ) {
        locationMonitor?.stop()
        locationMonitor = null
        if (token != null && (runtime == null || runtime.isSessionOwner(token))) {
            runtime?.setLocationActive(false, token)
        }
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
            val testHook = startForegroundForTest
            when {
                testHook != null -> {
                    testHook(notification)
                }

                Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q -> {
                    startForeground(NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION)
                }

                else -> {
                    startForeground(NOTIFICATION_ID, notification)
                }
            }
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
            false
        }

    private fun cleanupSession(
        runtime: AndroidGuidanceRuntime?,
        token: Any?,
    ) {
        runJob?.cancel()
        runJob = null
        tickerJob?.cancel()
        tickerJob = null
        arrivalStopJob?.cancel()
        arrivalStopJob = null
        locationMonitor?.stop()
        locationMonitor = null
        speaker?.shutdown()
        speaker = null
        speakerReady.value = null
        lastNotification = null
        lastVoiceEnabled = null
        val ownsSession = token != null && (runtime == null || runtime.isSessionOwner(token))
        if (ownsSession) {
            runtime?.onServiceStopped(token)
            stopForeground(STOP_FOREGROUND_REMOVE)
            getSystemService(NotificationManager::class.java)?.cancel(NOTIFICATION_ID)
        }
    }

    private fun stopCleanly(runtime: AndroidGuidanceRuntime?) {
        val token = activeSessionToken
        activeSessionToken = null
        cleanupSession(runtime, token)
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
        internal var serviceDispatcher: CoroutineDispatcher? = null
        internal var startForegroundForTest: ((Notification) -> Unit)? = null
        internal var requestLocationUpdatesForTest: ((LocationManager, String, Long, Float, LocationListener) -> Unit)? = null
        internal const val CHANNEL_ID = "guidance"
        internal const val NOTIFICATION_ID = 1001
        internal const val ACTION_START = "to.pubky.maps.android.guidance.START"
        internal const val ACTION_END = "to.pubky.maps.android.guidance.END"
        internal const val ACTION_OPEN_GUIDANCE = "to.pubky.maps.android.guidance.OPEN"
        private const val REQUEST_OPEN = 1001
        private const val REQUEST_END = 1002
        private const val ROAD_TICK_MS = 1_000L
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
            val publicVersion =
                Notification
                    .Builder(context, CHANNEL_ID)
                    .setSmallIcon(R.drawable.ic_guidance_notification)
                    .setContentTitle("Turn-by-turn guidance")
                    .setOngoing(true)
                    .setCategory(Notification.CATEGORY_NAVIGATION)
                    .setLocalOnly(true)
                    .build()
            return Notification
                .Builder(context, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_guidance_notification)
                .setContentTitle(content.title)
                .setContentText(content.body)
                .setContentIntent(openPending)
                .setOngoing(true)
                .setOnlyAlertOnce(true)
                .setCategory(Notification.CATEGORY_NAVIGATION)
                .setVisibility(Notification.VISIBILITY_PRIVATE)
                .setPublicVersion(publicVersion)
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

/**
 * Checks permission, global location toggle, and at least one enabled permitted provider so
 * [GuidanceService] never treats held permissions alone as active location when no monitor runs.
 */
internal fun isGuidanceLocationAvailable(context: Context): Boolean {
    val manager = context.getSystemService(LocationManager::class.java) ?: return false
    val hasFine = hasFineLocationPermission(context)
    val hasCoarse = hasCoarseLocationPermission(context)
    if (!hasFine && !hasCoarse) return false
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P &&
        !runCatching { manager.isLocationEnabled }.getOrDefault(false)
    ) {
        return false
    }
    val providers =
        if (hasFine) {
            listOf(LocationManager.GPS_PROVIDER, LocationManager.FUSED_PROVIDER, LocationManager.NETWORK_PROVIDER)
        } else {
            listOf(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER)
        }
    return providers.any { provider -> runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false) }
}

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
    private val requestUpdates: (LocationManager, String, Long, Float, LocationListener) -> Unit =
        { manager, provider, minTimeMs, minDistanceM, listener ->
            @SuppressLint("MissingPermission")
            manager.requestLocationUpdates(provider, minTimeMs, minDistanceM, listener, Looper.getMainLooper())
        },
    private val onAvailabilityChanged: (Boolean) -> Unit = {},
    private val nowElapsedNanos: () -> Long = { SystemClock.elapsedRealtimeNanos() },
    private val nowElapsedMs: () -> Long = { SystemClock.elapsedRealtime() },
    private val onFix: (GeoPoint, Double?, Instant, Duration) -> Boolean,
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
                val listener = locationListener { location -> handleLocation(location, isGps = true) }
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
            val listener = locationListener { location -> handleLocation(location, isGps = false) }
            val minTime = if (gpsListener == null) UPDATE_INTERVAL_MS else FALLBACK_INTERVAL_MS
            val minDist = if (gpsListener == null) 0f else FALLBACK_MIN_DISTANCE_METERS
            if (requestFirstProvider(manager, available, fallbackCandidates, listener, minTime, minDist)) {
                fallbackListener = listener
                registered = true
            }
        } else {
            val coarseCandidates =
                buildList {
                    add(LocationManager.NETWORK_PROVIDER)
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) add(LocationManager.FUSED_PROVIDER)
                }
            val listener = locationListener { location -> handleLocation(location, isGps = false) }
            if (requestFirstProvider(manager, available, coarseCandidates, listener)) {
                fallbackListener = listener
                registered = true
            }
        }
        return registered
    }

    private fun handleLocation(
        location: Location,
        isGps: Boolean,
    ) {
        val (pt, acc, ts) = locationToGuidanceFix(location) ?: return
        val nowMs = nowElapsedMs()
        if (!isGps && lastGpsFixElapsedMs != 0L && nowMs - lastGpsFixElapsedMs <= GPS_PREFERENCE_WINDOW_MS) {
            return
        }
        val fixNanos = location.elapsedRealtimeNanos
        val age =
            if (fixNanos > 0L) {
                (nowElapsedNanos() - fixNanos).coerceAtLeast(0L).nanoseconds
            } else {
                Duration.ZERO
            }
        if (!onFix(pt, acc, ts, age)) return
        if (isGps) lastGpsFixElapsedMs = nowMs
    }

    fun stop() {
        val manager = locationManager ?: return
        gpsListener?.let { runCatching { manager.removeUpdates(it) } }
        fallbackListener?.let { runCatching { manager.removeUpdates(it) } }
        gpsListener = null
        fallbackListener = null
        lastGpsFixElapsedMs = 0L
    }

    fun isLocationAvailable(): Boolean = isGuidanceLocationAvailable(context)

    private fun locationListener(onLocation: (Location) -> Unit): LocationListener =
        object : LocationListener {
            override fun onLocationChanged(location: Location) = onLocation(location)

            @Deprecated("Deprecated in Java")
            override fun onStatusChanged(
                provider: String?,
                status: Int,
                extras: Bundle?,
            ) = Unit

            // Abstract on Android 8-9 (API 26-28); keep explicit overrides alongside minSdk 26.
            override fun onProviderEnabled(provider: String) {
                onAvailabilityChanged(isLocationAvailable())
            }

            override fun onProviderDisabled(provider: String) {
                onAvailabilityChanged(isLocationAvailable())
            }
        }

    private fun isProviderEnabled(
        manager: LocationManager,
        provider: String,
    ): Boolean = runCatching { manager.isProviderEnabled(provider) }.getOrDefault(false)

    private fun orderedProviders(
        manager: LocationManager,
        available: List<String>,
        candidates: List<String>,
    ): List<String> {
        val inAvailable = candidates.filter { it in available }.distinct()
        val (enabled, disabled) = inAvailable.partition { isProviderEnabled(manager, it) }
        return enabled + disabled
    }

    private fun requestFirstProvider(
        manager: LocationManager,
        available: List<String>,
        candidates: List<String>,
        listener: LocationListener,
        minTimeMs: Long = UPDATE_INTERVAL_MS,
        minDistanceM: Float = 0f,
    ): Boolean =
        orderedProviders(manager, available, candidates).any { provider ->
            tryRequest(manager, provider, listener, minTimeMs, minDistanceM)
        }

    private fun tryRequest(
        manager: LocationManager,
        provider: String,
        listener: LocationListener,
        minTimeMs: Long = UPDATE_INTERVAL_MS,
        minDistanceM: Float = 0f,
    ): Boolean =
        try {
            requestUpdates(manager, provider, minTimeMs, minDistanceM, listener)
            true
        } catch (_: SecurityException) {
            false
        } catch (_: IllegalStateException) {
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
