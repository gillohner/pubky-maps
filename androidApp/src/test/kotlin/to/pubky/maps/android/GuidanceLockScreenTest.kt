package to.pubky.maps.android

import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.content.Intent
import android.location.LocationManager
import android.media.AudioAttributes
import android.media.AudioManager
import android.net.Uri
import android.os.Looper
import android.os.PowerManager
import android.os.VibrationEffect
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.material3.TextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadow.api.Shadow
import org.robolectric.shadows.ShadowSystemVibrator
import org.robolectric.shadows.ShadowTextToSpeech
import org.robolectric.shadows.ShadowVibrator
import org.w3c.dom.Element
import to.pubky.maps.AppInfo
import to.pubky.maps.AppNavigation
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.EstimatedLocation
import to.pubky.maps.map.GuidanceSpeechEffect
import to.pubky.maps.map.GuidanceVibrationEffect
import to.pubky.maps.map.LockedGuidanceContent
import to.pubky.maps.map.LockedGuidanceOverlayHost
import to.pubky.maps.map.LockedGuidancePageHost
import to.pubky.maps.map.PositionTrouble
import to.pubky.maps.map.buildLockedGuidanceUi
import to.pubky.maps.map.guidanceNotice
import to.pubky.maps.offline.OfflineMaps
import to.pubky.maps.offline.regions.Regions
import to.pubky.maps.routing.AndroidSpeaker
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceBackground
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.Speaker
import to.pubky.maps.routing.TollTraceRouting
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.routing.hasArrived
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.ui.PubkyMapsTheme
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.time.Instant

/**
 * Second-activity lock-screen guidance tests:
 * - Manifest keeps MainActivity free of showWhenLocked/turnScreenOn and configures
 *   LockedGuidanceActivity as unexported, singleInstance, empty taskAffinity, excludeFromRecents,
 *   never turnScreenOn, and with no USE_FULL_SCREEN_INTENT permission;
 * - AndroidLockScreenGuidance launches LockedGuidanceActivity from MainActivity.onPause() while
 *   non-interactive (falling back to ACTION_SCREEN_OFF only when no page was created yet) when all
 *   five conditions hold (pre-arrival guidance, setting on, MainActivity in front, map open,
 *   secure lock), never starts on interactive pauses, and never crashes or retries on refusal;
 * - LockedGuidanceActivity finishes on creation without guidance, ACTION_USER_PRESENT, interactive
 *   unlocked resume / screen-on, End, arrival (even while stopped), and setting turned off, and
 *   ignores anything in its Intent;
 * - Half-typed text and a planned route in MainActivity's NavHost remain untouched across screen
 *   off and on;
 * - LockedGuidanceContent exposes no way to another page.
 */
@OptIn(ExperimentalTestApi::class, ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w412dp-h915dp-notnight-mdpi")
class GuidanceLockScreenTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val origin = GeoPoint(47.3769, 8.5417)
    private val mid = GeoPoint(47.3735, 8.5432)
    private val destination = GeoPoint(47.3702, 8.5450)
    private val route =
        Route(
            seconds = 300.0,
            meters = 1400.0,
            points = listOf(origin, mid, destination),
            steps =
                listOf(
                    RouteStep("Drive south.", Turn.Depart, 700.0, origin, 0),
                    RouteStep("Turn right onto Bahnhofstrasse.", Turn.Right, 700.0, mid, 1),
                    RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, destination, 2),
                ),
        )

    private var activeScope: CoroutineScope? = null

    @After
    fun tearDown() {
        LockedGuidanceActivity.testHost = null
        GuidanceService.testRuntime = null
        GuidanceService.serviceDispatcher = null
        GuidanceService.startForegroundForTest = null
        onShowWhenLockedForTest = null
        CountingShadowSystemVibrator.vibrateCount = 0
        activeScope?.cancel()
        activeScope = null
    }

    private class FakeGuidanceBackground(
        speechOwnedInitial: Boolean = true,
        speakerAvailableInitial: Boolean? = true,
        locationActiveInitial: Boolean = true,
    ) : GuidanceBackground {
        val mutableSpeechOwned = MutableStateFlow(speechOwnedInitial)
        val mutableSpeakerAvailable = MutableStateFlow(speakerAvailableInitial)
        val mutableLocationActive = MutableStateFlow(locationActiveInitial)
        override val locationActive: StateFlow<Boolean> = mutableLocationActive.asStateFlow()
        override val speechOwned: StateFlow<Boolean> = mutableSpeechOwned.asStateFlow()
        override val speakerAvailable: StateFlow<Boolean?> = mutableSpeakerAvailable.asStateFlow()

        override fun prepareStart(onReady: () -> Unit) = onReady()
    }

    private class FakeSettingsRepository(
        initial: AppSettings = AppSettings(),
    ) : SettingsRepository {
        private val flow = MutableStateFlow<AppSettings?>(initial)
        override val settings: StateFlow<AppSettings?> = flow.asStateFlow()
        override val stored: Flow<AppSettings> = MutableStateFlow(initial)
        override val storedState = MutableStateFlow<AppSettings?>(initial)

        override fun update(transform: (AppSettings) -> AppSettings): Job {
            flow.value = transform(flow.value ?: AppSettings())
            return Job().apply { complete() }
        }
    }

    private fun newDirections(
        startGuiding: Boolean = true,
        arrived: Boolean = false,
    ): DirectionsController {
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        activeScope = scope
        val controller =
            DirectionsController(
                routing = Routing { _, _ -> RouteAnswer.Found(route, server = "https://valhalla.example") },
                scope = scope,
                health = ServiceHealth(),
                emissionZonesProvider = { emptyList() },
                camerasOnRoute = { _, _ -> null },
            )
        controller.start("osm:node/1", destination, origin)
        compose.waitUntil(5_000) { controller.directions.value?.status is to.pubky.maps.routing.RouteStatus.Found }
        if (startGuiding) {
            controller.startGuidance(origin, placeName = "Kunsthaus")
            if (arrived) {
                controller.guide(destination, accuracyMeters = 5.0)
                assertTrue(controller.directions.value?.hasArrived == true)
            }
        }
        return controller
    }

    private fun manifestActivities(): Pair<List<Element>, Set<String>> {
        val manifest =
            listOf(
                File("src/main/AndroidManifest.xml"),
                File("androidApp/src/main/AndroidManifest.xml"),
            ).first { it.isFile }
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        val activities =
            (0 until doc.getElementsByTagName("activity").length)
                .map { doc.getElementsByTagName("activity").item(it) as Element }
        val permissions =
            (0 until doc.getElementsByTagName("uses-permission").length)
                .mapTo(mutableSetOf()) {
                    (doc.getElementsByTagName("uses-permission").item(it) as Element).getAttribute("android:name")
                }
        return activities to permissions
    }

    @Test
    fun manifestIsolatesLockedGuidanceActivityAndKeepsMainActivityClean() {
        val (activities, permissions) = manifestActivities()
        assertFalse("android.permission.USE_FULL_SCREEN_INTENT" in permissions)

        val main = activities.single { it.getAttribute("android:name") == ".android.MainActivity" }
        assertEquals("", main.getAttribute("android:showWhenLocked"))
        assertEquals("", main.getAttribute("android:turnScreenOn"))

        val locked = activities.single { it.getAttribute("android:name") == ".android.LockedGuidanceActivity" }
        assertEquals("false", locked.getAttribute("android:exported"))
        assertEquals("", locked.getAttribute("android:taskAffinity"))
        assertTrue(locked.hasAttribute("android:taskAffinity"))
        assertEquals("true", locked.getAttribute("android:excludeFromRecents"))
        assertEquals("singleInstance", locked.getAttribute("android:launchMode"))
        assertEquals("", locked.getAttribute("android:showWhenLocked"))
        assertEquals("", locked.getAttribute("android:turnScreenOn"))
        assertEquals(0, locked.getElementsByTagName("intent-filter").length)
    }

    @Test
    fun screenOffStartsLockedGuidanceOnlyWhenAllConditionsHold() {
        val app = RuntimeEnvironment.getApplication()
        val directions = newDirections(startGuiding = true)
        val settings = MutableStateFlow(AppSettings(guidanceOnLockScreen = true))
        var serviceRunning = true
        var secure = true
        var interactive = true
        var starts = 0
        val host =
            AndroidLockScreenGuidance(
                application = app,
                directions = { directions },
                settings = { settings.value },
                serviceRunning = { serviceRunning },
                isDeviceSecure = { secure },
                isInteractive = { interactive },
                startLockedGuidance = { starts += 1 },
            )
        try {
            host.onMainStarted()
            host.onMainResumed()
            host.onMapDestinationChanged(true)

            // 1. All conditions true -> starts once.
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, starts)

            // Duplicate ACTION_SCREEN_OFF before waking/returning to MainActivity does not re-launch.
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, starts)

            // Also works if onMainStopped() raced ahead of ACTION_SCREEN_OFF while screen went dark.
            host.onMainStarted()
            host.onMainResumed()
            interactive = false
            host.onMainStopped()
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, starts)
            interactive = true

            // 2. No background service (e.g. transit without location permission or refused service) -> does not start.
            host.onMainStarted()
            host.onMainResumed()
            serviceRunning = false
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, starts)
            serviceRunning = true

            // 3. Setting off -> does not start.
            host.onMainStarted()
            host.onMainResumed()
            settings.value = AppSettings(guidanceOnLockScreen = false)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, starts)
            settings.value = AppSettings(guidanceOnLockScreen = true)

            // 4. Map not open -> does not start.
            host.onMainResumed()
            host.onMapDestinationChanged(false)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, starts)
            host.onMapDestinationChanged(true)

            // 5. App not in front (left while screen stayed on) -> does not start.
            interactive = true
            host.onMainResumed()
            host.onMainStopped()
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, starts)

            // 6. Phone without secure lock -> does not start.
            host.onMainStarted()
            host.onMainResumed()
            secure = false
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, starts)
            secure = true

            // 7. Arrived -> does not start.
            host.onMainResumed()
            directions.guide(destination, accuracyMeters = 5.0)
            assertTrue(directions.directions.value?.hasArrived == true)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, starts)

            // 8. Guidance ended -> does not start.
            host.onMainResumed()
            directions.endGuidance()
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, starts)
        } finally {
            host.unregister()
        }
    }

    @Test
    fun sleepStartsOnceOnPauseNonSleepPauseNeverStartsAndScreenOffRetriesOnlyIfUncreated() {
        val app = RuntimeEnvironment.getApplication()
        val directions = newDirections(startGuiding = true)
        var interactive = true
        var starts = 0
        var createOnLaunch = true
        lateinit var host: AndroidLockScreenGuidance
        host =
            AndroidLockScreenGuidance(
                application = app,
                directions = { directions },
                settings = { AppSettings(guidanceOnLockScreen = true) },
                serviceRunning = { true },
                isDeviceSecure = { true },
                isInteractive = { interactive },
                startLockedGuidance = {
                    starts += 1
                    if (createOnLaunch) host.onLockedGuidanceCreated()
                },
            )
        try {
            host.onMainStarted()
            host.onMainResumed()
            host.onMapDestinationChanged(true)

            // 1. Sleep with the map in front: onMainPaused(non-interactive) starts once, ACTION_SCREEN_OFF skips.
            interactive = false
            host.onMainPaused(compose.activity)
            host.onMainStopped()
            assertEquals(1, starts)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, starts)

            // Wake/unlock back to MainActivity, then sleep with ACTION_SCREEN_OFF arriving BEFORE onMainPaused: starts once.
            interactive = true
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()
            host.onMainStarted()
            host.onMainResumed()
            interactive = false
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(2, starts)
            host.onMainPaused(compose.activity)
            host.onMainStopped()
            assertEquals(2, starts)

            // 2. Non-sleep pauses (dialog / other app / split screen / recents while interactive) never start,
            // and a subsequent ACTION_SCREEN_OFF while that overlay/app/recents is in front also never starts.
            interactive = true
            for (reason in listOf("dialog", "otherApp", "splitScreen", "recents")) {
                host.onMainStarted()
                host.onMainResumed()
                host.onMainPaused(compose.activity)
                assertEquals("pause for $reason must not launch", 2, starts)
                if (reason == "otherApp") {
                    host.onMainStopped()
                }
                interactive = false
                app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals("screen off while $reason is in front must not launch", 2, starts)
                interactive = true
            }

            // 3. Second try via ACTION_SCREEN_OFF runs ONLY when LockedGuidanceActivity was NOT created on pause.
            createOnLaunch = false
            host.onMainStarted()
            host.onMainResumed()
            interactive = false
            host.onMainPaused(compose.activity)
            host.onMainStopped()
            assertEquals(3, starts)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(4, starts)

            // Duplicate screen-off after the second try does not start a third time.
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(4, starts)

            // 4. Configuration change pause (even if non-interactive) never starts.
            interactive = true
            host.onMainStarted()
            host.onMainResumed()
            val configActivity =
                object : ComponentActivity() {
                    override fun isChangingConfigurations(): Boolean = true
                }
            interactive = false
            host.onMainPaused(configActivity)
            assertEquals(4, starts)
        } finally {
            host.unregister()
        }
    }

    @Test
    fun refusedBackgroundLaunchDoesNotCrashOrRetry() {
        val app = RuntimeEnvironment.getApplication()
        val directions = newDirections(startGuiding = true)
        var attempts = 0
        val host =
            AndroidLockScreenGuidance(
                application = app,
                directions = { directions },
                settings = { AppSettings(guidanceOnLockScreen = true) },
                serviceRunning = { true },
                isDeviceSecure = { true },
                isInteractive = { true },
                startLockedGuidance = {
                    attempts += 1
                    throw SecurityException("BAL blocked")
                },
            )
        try {
            host.onMainStarted()
            host.onMainResumed()
            host.onMapDestinationChanged(true)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, attempts)
        } finally {
            host.unregister()
        }
    }

    private fun setupLockedHost(
        directions: DirectionsController?,
        settings: FakeSettingsRepository,
        guidanceBackground: GuidanceBackground? = FakeGuidanceBackground(),
        pageOverride: (@Composable (DirectionsController, SettingsRepository, () -> Unit) -> Unit)? = { d, _, _ ->
            val open = d.directions.collectAsState().value
            if (open != null) {
                Text("Locked:${open.guiding}:${open.hasArrived}")
            }
        },
    ) {
        LockedGuidanceActivity.testHost =
            object : LockedGuidanceHost {
                override val directions: DirectionsController? = directions
                override val settingsRepository: SettingsRepository = settings
                override val guidanceBackground: GuidanceBackground? = guidanceBackground
                override val regions: Regions? = null
                override val offlineMaps: OfflineMaps? = null
                override val pageOverride = pageOverride

                override fun prepareMapRuntime() = Unit
            }
    }

    private fun setKeyguardAndPower(
        locked: Boolean,
        interactive: Boolean,
    ) {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app.getSystemService(KeyguardManager::class.java)).setKeyguardLocked(locked)
        shadowOf(app.getSystemService(PowerManager::class.java)).setIsInteractive(interactive)
    }

    @Test
    fun lockedActivityCreatedWithoutActiveGuidanceFinishesBeforeShowWhenLocked() {
        val showWhenLockedCalls = mutableListOf<Boolean>()
        onShowWhenLockedForTest = { _, show -> showWhenLockedCalls.add(show) }
        setKeyguardAndPower(locked = true, interactive = true)

        // Null directions
        setupLockedHost(directions = null, settings = FakeSettingsRepository())
        val controller1 = Robolectric.buildActivity(LockedGuidanceActivity::class.java).create()
        assertTrue(controller1.get().isFinishing)
        assertTrue(showWhenLockedCalls.isEmpty())

        // Not guiding
        val planned = newDirections(startGuiding = false)
        setupLockedHost(directions = planned, settings = FakeSettingsRepository())
        val controller2 = Robolectric.buildActivity(LockedGuidanceActivity::class.java).create()
        assertTrue(controller2.get().isFinishing)
        assertTrue(showWhenLockedCalls.isEmpty())

        // Already arrived
        val arrived = newDirections(startGuiding = true, arrived = true)
        setupLockedHost(directions = arrived, settings = FakeSettingsRepository())
        val controller3 = Robolectric.buildActivity(LockedGuidanceActivity::class.java).create()
        assertTrue(controller3.get().isFinishing)
        assertTrue(showWhenLockedCalls.isEmpty())

        // Setting off
        val active = newDirections(startGuiding = true)
        setupLockedHost(directions = active, settings = FakeSettingsRepository(AppSettings(guidanceOnLockScreen = false)))
        val controller4 = Robolectric.buildActivity(LockedGuidanceActivity::class.java).create()
        assertTrue(controller4.get().isFinishing)
        assertTrue(showWhenLockedCalls.isEmpty())

        // No background service owning the session
        setupLockedHost(
            directions = active,
            settings = FakeSettingsRepository(),
            guidanceBackground = FakeGuidanceBackground(speechOwnedInitial = false),
        )
        val controller5 = Robolectric.buildActivity(LockedGuidanceActivity::class.java).create()
        assertTrue(controller5.get().isFinishing)
        assertTrue(showWhenLockedCalls.isEmpty())

        setupLockedHost(
            directions = active,
            settings = FakeSettingsRepository(),
            guidanceBackground = null,
        )
        val controller6 = Robolectric.buildActivity(LockedGuidanceActivity::class.java).create()
        assertTrue(controller6.get().isFinishing)
        assertTrue(showWhenLockedCalls.isEmpty())
    }

    @Test
    fun lockedActivityFinishesOnUserPresentAndUnlockedResumeAndEndAndArrivalAndSettingOff() {
        val app = RuntimeEnvironment.getApplication()

        // 1. ACTION_USER_PRESENT finishes immediately (and never sets FLAG_TURN_SCREEN_ON).
        run {
            val flags = mutableListOf<Boolean>()
            onShowWhenLockedForTest = { _, show -> flags.add(show) }
            setKeyguardAndPower(locked = true, interactive = false)
            val directions = newDirections(startGuiding = true)
            val settings = FakeSettingsRepository()
            setupLockedHost(directions, settings)
            val intent =
                LockedGuidanceActivity.createIntent(app).apply {
                    action = "com.example.IGNORED"
                    data = Uri.parse("geo:1,2")
                    putExtra("secret", "ignored")
                }
            val controller =
                Robolectric
                    .buildActivity(LockedGuidanceActivity::class.java, intent)
                    .create()
                    .start()
                    .resume()
            val activity = controller.get()
            assertFalse(activity.isFinishing)
            assertEquals(listOf(true), flags)
            assertEquals(0, activity.window.attributes.flags and WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON)

            // Resuming while screen is still off (!interactive) even if keyguard is momentarily unlocked stays open.
            setKeyguardAndPower(locked = false, interactive = false)
            controller.pause().resume()
            assertFalse(activity.isFinishing)

            app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(activity.isFinishing)
            controller.pause().stop().destroy()
        }

        // 2. Resumed while interactive and keyguard unlocked finishes.
        run {
            setKeyguardAndPower(locked = true, interactive = true)
            val directions = newDirections(startGuiding = true)
            setupLockedHost(directions, FakeSettingsRepository())
            val controller =
                Robolectric
                    .buildActivity(LockedGuidanceActivity::class.java)
                    .create()
                    .start()
                    .resume()
            assertFalse(controller.get().isFinishing)

            setKeyguardAndPower(locked = false, interactive = true)
            controller.pause().resume()
            assertTrue(controller.get().isFinishing)
            controller.pause().stop().destroy()
        }

        // 3. ACTION_SCREEN_ON while unlocked finishes.
        run {
            setKeyguardAndPower(locked = true, interactive = false)
            val directions = newDirections(startGuiding = true)
            setupLockedHost(directions, FakeSettingsRepository())
            val controller =
                Robolectric
                    .buildActivity(LockedGuidanceActivity::class.java)
                    .create()
                    .start()
                    .resume()
            assertFalse(controller.get().isFinishing)

            setKeyguardAndPower(locked = false, interactive = true)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controller.get().isFinishing)
            controller.pause().stop().destroy()
        }

        // 4. End finishes (and ends guidance).
        run {
            setKeyguardAndPower(locked = true, interactive = true)
            val directions = newDirections(startGuiding = true)
            setupLockedHost(directions, FakeSettingsRepository())
            val controller =
                Robolectric
                    .buildActivity(LockedGuidanceActivity::class.java)
                    .create()
                    .start()
                    .resume()
            assertFalse(controller.get().isFinishing)

            directions.endGuidance()
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controller.get().isFinishing)
            assertFalse(directions.directions.value?.guiding == true)
            controller.pause().stop().destroy()
        }

        // 5. Arrival finishes even while activity is stopped (screen off).
        run {
            setKeyguardAndPower(locked = true, interactive = false)
            val directions = newDirections(startGuiding = true)
            setupLockedHost(directions, FakeSettingsRepository())
            val controller =
                Robolectric
                    .buildActivity(LockedGuidanceActivity::class.java)
                    .create()
                    .start()
                    .resume()
                    .pause()
                    .stop()
            assertFalse(controller.get().isFinishing)

            directions.guide(destination, accuracyMeters = 5.0)
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(directions.directions.value?.hasArrived == true)
            assertTrue(controller.get().isFinishing)
            controller.destroy()
        }

        // 6. Turning setting off finishes.
        run {
            setKeyguardAndPower(locked = true, interactive = true)
            val directions = newDirections(startGuiding = true)
            val settings = FakeSettingsRepository(AppSettings(guidanceOnLockScreen = true))
            setupLockedHost(directions, settings)
            val controller =
                Robolectric
                    .buildActivity(LockedGuidanceActivity::class.java)
                    .create()
                    .start()
                    .resume()
            assertFalse(controller.get().isFinishing)

            settings.update { it.copy(guidanceOnLockScreen = false) }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controller.get().isFinishing)
            controller.pause().stop().destroy()
        }

        // 7. Service ending while guidance stays running finishes the locked activity.
        run {
            setKeyguardAndPower(locked = true, interactive = true)
            val directions = newDirections(startGuiding = true)
            val bg = FakeGuidanceBackground(speechOwnedInitial = true)
            setupLockedHost(directions, FakeSettingsRepository(), guidanceBackground = bg)
            val controller =
                Robolectric
                    .buildActivity(LockedGuidanceActivity::class.java)
                    .create()
                    .start()
                    .resume()
            assertFalse(controller.get().isFinishing)

            bg.mutableSpeechOwned.value = false
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(controller.get().isFinishing)
            assertTrue(directions.directions.value?.guiding == true)
            controller.pause().stop().destroy()
        }
    }

    @Test
    fun appNavigationTracksMapDestinationAndScreenOffOnLeavesHalfTypedTextAndPlannedRouteUntouched() {
        val app = RuntimeEnvironment.getApplication()
        val settingsRepo = FakeSettingsRepository(AppSettings(guidanceOnLockScreen = true))
        val directions = newDirections(startGuiding = false)
        var onMap = false
        var mapMountCount = 0
        var mapDisposeCount = 0
        var starts = 0
        var serviceRunning = false
        var lockedController: org.robolectric.android.controller.ActivityController<LockedGuidanceActivity>? = null
        val lockHost =
            AndroidLockScreenGuidance(
                application = app,
                directions = { directions },
                settings = { settingsRepo.settings.value },
                serviceRunning = { serviceRunning },
                isDeviceSecure = { true },
                isInteractive = { app.getSystemService(PowerManager::class.java)?.isInteractive != false },
                startLockedGuidance = {
                    starts += 1
                    setupLockedHost(directions, settingsRepo)
                    lockedController =
                        Robolectric
                            .buildActivity(LockedGuidanceActivity::class.java)
                            .create()
                            .start()
                            .resume()
                },
            )
        val lifecycleObserver =
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) = lockHost.onMainStarted()

                override fun onResume(owner: LifecycleOwner) = lockHost.onMainResumed()

                override fun onPause(owner: LifecycleOwner) = lockHost.onMainPaused(compose.activity)

                override fun onStop(owner: LifecycleOwner) = lockHost.onMainStopped()
            }
        compose.activity.lifecycle.addObserver(lifecycleObserver)
        try {
            compose.setContent {
                PubkyMapsTheme {
                    AppNavigation(
                        appInfo = AppInfo("0.4.0", 1L),
                        settings = settingsRepo.settings.collectAsState().value ?: AppSettings(),
                        settingsRepository = settingsRepo,
                        loadLicences = { "" },
                        updates = null,
                        updatesState = null,
                        account = null,
                        links = null,
                        search = null,
                        places = null,
                        writes = null,
                        offline = null,
                        regions = null,
                        onMapDrawn = {},
                        lastMapView = null,
                        lastRoute = null,
                        tracks = null,
                        onMapRenderStats = null,
                        onMapDestinationChange = {
                            onMap = it
                            lockHost.onMapDestinationChanged(it)
                        },
                    ) { ui ->
                        DisposableEffect(Unit) {
                            mapMountCount += 1
                            onDispose { mapDisposeCount += 1 }
                        }
                        var draft by rememberSaveable { mutableStateOf("") }
                        Column {
                            TextField(value = draft, onValueChange = { draft = it }, label = { Text("Search draft") })
                            Text("Planned:${directions.directions.collectAsState().value?.placeUri}")
                            Button(onClick = ui.onOpenYou) { Text("Open You") }
                        }
                    }
                }
            }
            compose.waitForIdle()
            assertTrue(onMap)
            assertEquals(1, mapMountCount)

            compose.onNodeWithText("Search draft").performTextInput("Bahnhofstrasse")
            compose.waitForIdle()

            // 1. Screen off and screen on across MainActivity while not guiding: nothing launches, draft and route stay.
            setKeyguardAndPower(locked = true, interactive = false)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(0, starts)

            setKeyguardAndPower(locked = false, interactive = true)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            assertEquals(1, mapMountCount)
            assertEquals(0, mapDisposeCount)
            compose.onNodeWithText("Bahnhofstrasse").assertIsDisplayed()
            compose.onNodeWithText("Planned:osm:node/1").assertIsDisplayed()

            // 2. Active guidance screen-off opens LockedGuidanceActivity; screen-on + unlock finishes it and
            // resumes MainActivity with the half-typed draft and NavHost still mounted.
            directions.startGuidance(origin, placeName = "Kunsthaus")
            serviceRunning = true
            setKeyguardAndPower(locked = true, interactive = false)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)
            assertEquals(1, starts)
            val launched = checkNotNull(lockedController)
            assertFalse(launched.get().isFinishing)

            setKeyguardAndPower(locked = false, interactive = true)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_ON))
            app.sendBroadcast(Intent(Intent.ACTION_USER_PRESENT))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(launched.get().isFinishing)
            launched.pause().stop().destroy()
            lockedController = null
            compose.activityRule.scenario.moveToState(Lifecycle.State.RESUMED)
            compose.waitForIdle()
            assertEquals(1, mapMountCount)
            assertEquals(0, mapDisposeCount)
            compose.onNodeWithText("Bahnhofstrasse").assertIsDisplayed()

            // 3. Leaving MapDestination reports onMap = false so screen-off during guidance from You does not launch.
            compose.onNodeWithText("Open You").performClick()
            compose.waitForIdle()
            assertFalse(onMap)
            setKeyguardAndPower(locked = true, interactive = false)
            app.sendBroadcast(Intent(Intent.ACTION_SCREEN_OFF))
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, starts)
        } finally {
            lockedController?.pause()?.stop()?.destroy()
            compose.activity.lifecycle.removeObserver(lifecycleObserver)
            lockHost.unregister()
        }
    }

    @Test
    @Config(shadows = [CountingShadowSystemVibrator::class])
    fun oneTurnWithBothActivitiesAliveSpeaksOnceAndVibratesOnce() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        ShadowTextToSpeech.addLanguageAvailability(Locale.US)
        app.getSystemService(AudioManager::class.java).ringerMode = AudioManager.RINGER_MODE_NORMAL
        val vibrator = app.getSystemService(VibratorManager::class.java).defaultVibrator
        val shadowVibrator: ShadowVibrator = Shadow.extract(vibrator)

        val p0 = GeoPoint(47.3780, 8.5400)
        val p1 = GeoPoint(47.3760, 8.5400)
        val p2 = GeoPoint(47.3760, 8.5430)
        val p3 = GeoPoint(47.3740, 8.5430)
        val twoTurnRoute =
            Route(
                seconds = 60.0,
                meters = 670.0,
                points = listOf(p0, p1, p2, p3),
                steps =
                    listOf(
                        RouteStep("Drive south.", Turn.Depart, 222.0, p0, 0, seconds = 20.0),
                        RouteStep("Turn left onto Street 1.", Turn.Left, 226.0, p1, 1, seconds = 20.0),
                        RouteStep("Turn right onto Street 2.", Turn.Right, 222.0, p2, 2, seconds = 20.0),
                        RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, p3, 3),
                    ),
            )

        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
        activeScope = scope
        val directions =
            DirectionsController(
                routing = Routing { _, _ -> RouteAnswer.Found(twoTurnRoute, server = "https://valhalla.example") },
                scope = scope,
                health = ServiceHealth(),
                emissionZonesProvider = { emptyList() },
                camerasOnRoute = { _, _ -> null },
            )
        directions.start("osm:node/1", p3, p0)
        compose.waitUntil(5_000) { directions.directions.value?.status is to.pubky.maps.routing.RouteStatus.Found }

        val settingsRepo = FakeSettingsRepository(AppSettings(guidanceOnLockScreen = true, voiceGuidance = true))
        val foreground = MutableStateFlow(true)
        var serviceController: org.robolectric.android.controller.ServiceController<GuidanceService>? = null
        val dispatcher = UnconfinedTestDispatcher()
        GuidanceService.serviceDispatcher = dispatcher
        GuidanceService.startForegroundForTest = {}
        lateinit var runtime: AndroidGuidanceRuntime
        runtime =
            AndroidGuidanceRuntime(
                application = app,
                directions = directions,
                settings = settingsRepo,
                mainScope = scope,
                ioScope = scope,
                startService = { ctx ->
                    serviceController =
                        Robolectric
                            .buildService(
                                GuidanceService::class.java,
                                Intent(ctx, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                            ).create()
                            .startCommand(0, 0)
                    true
                },
                isAppForeground = foreground,
            )
        GuidanceService.testRuntime = runtime
        runtime.start()
        directions.startGuidance(p0, accuracyMeters = 5.0, placeName = "Kunsthaus")
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(runtime.speechOwned.value)

        // Initialize GuidanceService's sole TextToSpeech instance.
        val serviceTts = ShadowTextToSpeech.getLastTextToSpeechInstance()
        val serviceEngine = shadowOf(serviceTts)
        serviceEngine.onInitListener.onInit(TextToSpeech.SUCCESS)
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(runtime.speakerAvailable.value == true)
        val initialSpokenCount = serviceEngine.spokenTextList.size

        // Compose MainActivity guidance audio/vibration effects (as GuidanceRoute does), then stop MainActivity.
        var mainAlive by mutableStateOf(true)
        compose.setContent {
            if (!mainAlive) return@setContent
            val open = directions.directions.collectAsState().value
            val settings = settingsRepo.settings.collectAsStateWithLifecycle().value
            val bgSpeechOwned = runtime.speechOwned.collectAsStateWithLifecycle().value
            val useInUiSpeaker = open?.guiding == true && !open.hasArrived && !bgSpeechOwned
            var speaker by remember { mutableStateOf<Speaker?>(null) }
            DisposableEffect(useInUiSpeaker) {
                if (!useInUiSpeaker) {
                    speaker = null
                    return@DisposableEffect onDispose {}
                }
                val engine = AndroidSpeaker(app) { speaker = it }
                onDispose {
                    speaker = null
                    engine.shutdown()
                }
            }
            GuidanceSpeechEffect(
                directions = directions,
                useInUiSpeaker = useInUiSpeaker,
                speaker = speaker,
                voice = settings?.voiceGuidance ?: true,
                distanceUnit = DistanceUnit.Kilometres,
            )
            GuidanceVibrationEffect(directions)
        }
        compose.waitForIdle()
        compose.activityRule.scenario.moveToState(Lifecycle.State.CREATED)

        // Start LockedGuidanceActivity over the lock screen with the real LockedGuidanceOverlayHost.
        setKeyguardAndPower(locked = true, interactive = true)
        var lockedComposed = false
        setupLockedHost(
            directions = directions,
            settings = settingsRepo,
            guidanceBackground = runtime,
            pageOverride = { d, sRepo, onUnlock ->
                val open = d.directions.collectAsState().value
                val s = sRepo.settings.collectAsState().value
                if (open != null && s != null) {
                    lockedComposed = true
                    LockedGuidanceOverlayHost(
                        directions = d,
                        open = open,
                        attribution = emptyList(),
                        offlineMode = s.offlineMode,
                        voiceGuidance = s.voiceGuidance,
                        onVoiceGuidanceChange = { on -> sRepo.update { cur -> cur.copy(voiceGuidance = on) } },
                        onRequestUnlock = onUnlock,
                        guidanceBackground = runtime,
                        following = true,
                        onRecenter = {},
                        lastKnownPoint = { null },
                        readPositionTrouble = { null },
                    ) {
                        Box(Modifier.fillMaxSize())
                    }
                }
            },
        )
        val lockedController =
            Robolectric
                .buildActivity(LockedGuidanceActivity::class.java)
                .create()
                .start()
                .resume()
                .visible()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(lockedController.get().isFinishing)
        assertTrue("LockedGuidanceActivity must compose LockedGuidanceOverlayHost", lockedComposed)

        // Neither MainActivity nor LockedGuidanceActivity created a second TextToSpeech engine.
        assertSame(serviceTts, ShadowTextToSpeech.getLastTextToSpeechInstance())

        // Turn 1: one turn with both activities alive -> one sentence, one vibration.
        vibrator.cancel()
        CountingShadowSystemVibrator.vibrateCount = 0
        directions.guide(GeoPoint(47.37615, 8.5400), accuracyMeters = 5.0)
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(initialSpokenCount + 1, serviceEngine.spokenTextList.size)
        assertEquals("Turn left onto Street 1.", serviceEngine.spokenTextList.last())
        assertEquals(1, CountingShadowSystemVibrator.vibrateCount)
        assertTrue(shadowVibrator.isVibrating)
        assertEquals(80L, shadowVibrator.milliseconds)
        assertSame(serviceTts, ShadowTextToSpeech.getLastTextToSpeechInstance())

        // Toggling voice off on LockedGuidanceActivity silences GuidanceService even while MainActivity is stopped
        // (MainActivity's collectAsStateWithLifecycle stays frozen at voiceGuidance = true).
        settingsRepo.update { it.copy(voiceGuidance = false) }
        shadowOf(Looper.getMainLooper()).idle()
        vibrator.cancel()
        CountingShadowSystemVibrator.vibrateCount = 0
        directions.guide(GeoPoint(47.3760, 8.54285), accuracyMeters = 5.0)
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(initialSpokenCount + 1, serviceEngine.spokenTextList.size)
        assertEquals(1, CountingShadowSystemVibrator.vibrateCount)
        assertTrue(shadowVibrator.isVibrating)
        assertEquals(80L, shadowVibrator.milliseconds)

        // Toggling voice back on while MainActivity is stopped still speaks the arrival sentence once (not swallowed
        // by a second UI speaker).
        settingsRepo.update { it.copy(voiceGuidance = true) }
        shadowOf(Looper.getMainLooper()).idle()
        vibrator.cancel()
        CountingShadowSystemVibrator.vibrateCount = 0
        directions.guide(p3, accuracyMeters = 5.0)
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(initialSpokenCount + 2, serviceEngine.spokenTextList.size)
        assertEquals("Your destination is on the right.", serviceEngine.spokenTextList.last())
        assertEquals(1, CountingShadowSystemVibrator.vibrateCount)
        assertTrue(shadowVibrator.isVibrating)
        assertEquals(250L, shadowVibrator.milliseconds)
        assertTrue(lockedController.get().isFinishing)

        // LockedGuidanceActivity / LockedGuidanceOverlayHost never triggers vibrations on its own when MainActivity is absent.
        mainAlive = false
        compose.waitForIdle()
        vibrator.cancel()
        CountingShadowSystemVibrator.vibrateCount = 0
        val soloDirections =
            DirectionsController(
                routing = Routing { _, _ -> RouteAnswer.Found(twoTurnRoute, server = "https://valhalla.example") },
                scope = scope,
                health = ServiceHealth(),
                emissionZonesProvider = { emptyList() },
                camerasOnRoute = { _, _ -> null },
            )
        soloDirections.start("osm:node/1", p3, p0)
        compose.waitUntil(5_000) { soloDirections.directions.value?.status is to.pubky.maps.routing.RouteStatus.Found }
        soloDirections.startGuidance(p0, accuracyMeters = 5.0, placeName = "Kunsthaus")
        val soloBg = FakeGuidanceBackground(speechOwnedInitial = true, speakerAvailableInitial = true)
        var soloComposed = false
        setupLockedHost(
            directions = soloDirections,
            settings = settingsRepo,
            guidanceBackground = soloBg,
            pageOverride = { d, sRepo, onUnlock ->
                val open = d.directions.collectAsState().value
                val s = sRepo.settings.collectAsState().value
                if (open != null && s != null) {
                    soloComposed = true
                    LockedGuidanceOverlayHost(
                        directions = d,
                        open = open,
                        attribution = emptyList(),
                        offlineMode = s.offlineMode,
                        voiceGuidance = s.voiceGuidance,
                        onVoiceGuidanceChange = { on -> sRepo.update { cur -> cur.copy(voiceGuidance = on) } },
                        onRequestUnlock = onUnlock,
                        guidanceBackground = soloBg,
                        following = true,
                        onRecenter = {},
                        lastKnownPoint = { null },
                        readPositionTrouble = { null },
                    ) {
                        Box(Modifier.fillMaxSize())
                    }
                }
            },
        )
        val soloLocked =
            Robolectric
                .buildActivity(LockedGuidanceActivity::class.java)
                .create()
                .start()
                .resume()
                .visible()
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue("LockedGuidanceActivity must compose LockedGuidanceOverlayHost", soloComposed)
        soloDirections.guide(GeoPoint(47.37615, 8.5400), accuracyMeters = 5.0)
        compose.waitForIdle()
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(0, CountingShadowSystemVibrator.vibrateCount)
        assertFalse("LockedGuidanceOverlayHost must not vibrate on its own", shadowVibrator.isVibrating)
        assertSame(serviceTts, ShadowTextToSpeech.getLastTextToSpeechInstance())

        soloLocked.pause().stop().destroy()
        lockedController.pause().stop().destroy()
        serviceController?.destroy()
    }

    @Test
    fun lockedPageInTunnelShowsEstimatedNoticeAndIndicatorThenClearsOnRealFix() {
        val app = RuntimeEnvironment.getApplication()
        shadowOf(app).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION,
        )
        val shadowLm = shadowOf(app.getSystemService(LocationManager::class.java))
        shadowLm.setLocationEnabled(true)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.FUSED_PROVIDER, true)

        val tunnelPoints =
            (0..20).map { i ->
                GeoPoint(47.0 + i * 0.0009, 8.6)
            }
        val tunnelRoute =
            Route(
                seconds = 100.0,
                meters = 2000.0,
                points = tunnelPoints,
                steps =
                    listOf(
                        RouteStep("Drive north.", Turn.Depart, 1000.0, tunnelPoints.first(), 0, seconds = 50.0),
                        RouteStep("Keep left onto A2.", Turn.KeepLeft, 1000.0, tunnelPoints[10], 10, seconds = 50.0),
                        RouteStep("Your destination is on the right.", Turn.Arrive, 0.0, tunnelPoints.last(), 20, seconds = 0.0),
                    ),
            )
        val traceJson =
            """{"units":"kilometers","edges":[{"tunnel":true,"toll":false,"length":2.0,"speed":72.0,"begin_shape_index":0,"end_shape_index":20}]}"""
        val routing =
            object : Routing, TollTraceRouting {
                override suspend fun route(
                    points: List<GeoPoint>,
                    mode: TravelMode,
                ): RouteAnswer = RouteAnswer.Found(tunnelRoute, "https://v.test")

                override suspend fun traceAttributes(
                    server: String,
                    encodedPolyline: String,
                ): String = traceJson
            }
        val testScope = TestScope()
        val dispatcher = StandardTestDispatcher(testScope.testScheduler)
        val directions =
            DirectionsController(
                routing = routing,
                scope = testScope,
                work = dispatcher,
                timeSource = testScope.testScheduler.timeSource,
            )
        directions.start("osm:node/1", tunnelPoints.last(), tunnelPoints.first(), mode = TravelMode.Car)
        testScope.runCurrent()
        directions.startGuidance(tunnelPoints.first(), 5.0, placeName = "Gotthard")
        testScope.advanceTimeBy(10_000)
        directions.guide(tunnelPoints[2], 5.0)
        testScope.runCurrent()

        var observedEstimated: EstimatedLocation? = null
        compose.setContent {
            PubkyMapsTheme {
                LockedGuidancePageHost(
                    directions = directions,
                    servers = ServerDefaults.lists,
                    offlineMode = false,
                    hasRegions = false,
                    customAreas = emptyList(),
                    voiceGuidance = true,
                    onVoiceGuidanceChange = {},
                    mapLayer = { _, estimatedLocation, _, _, content ->
                        observedEstimated = estimatedLocation
                        content(true, {}, { null }) {
                            Box(Modifier.fillMaxSize())
                        }
                    },
                )
            }
        }
        compose.waitForIdle()

        // Drive past the 2-3 s loss window inside the tunnel so dead reckoning activates.
        repeat(6) {
            testScope.advanceTimeBy(1_000)
            directions.tickGuidance()
        }
        testScope.runCurrent()
        compose.waitForIdle()

        val estimatedState = directions.directions.value!!
        assertTrue(estimatedState.tunnelEstimated)
        assertTrue(estimatedState.positionEstimated)
        compose.onNodeWithText("In a tunnel, position estimated").assertIsDisplayed()
        assertEquals(estimatedState.position, observedEstimated?.point)

        // A real GPS fix ends tunnel estimation: both the notice and the estimated dot clear.
        directions.guide(tunnelPoints[12], accuracyMeters = 5.0)
        testScope.runCurrent()
        compose.waitForIdle()

        val liveState = directions.directions.value!!
        assertFalse(liveState.tunnelEstimated)
        assertFalse(liveState.positionEstimated)
        assertTrue(compose.onAllNodesWithText("In a tunnel, position estimated").fetchSemanticsNodes().isEmpty())
        assertEquals(null, observedEstimated)
    }

    @Test
    fun lockedGuidancePageHasNoWayToAnotherPage() {
        val directions = newDirections(startGuiding = true)
        var unlockCount = 0
        var voiceOn = true
        var recentered = false
        val open =
            directions.directions.value!!.copy(
                stops = listOf(RouteStop("osm:node/9", mid, "Stop 1")),
            )
        val ui =
            buildLockedGuidanceUi(
                open = open,
                arrival = "12:05",
                following = false,
                onRecenter = { recentered = true },
                onRouteAgain = {},
                onEnd = directions::endGuidance,
                voice = voiceOn,
                onVoiceChange = { voiceOn = it },
                now = Instant.fromEpochMilliseconds(1_700_000_000_000L),
                positionTrouble = PositionTrouble.LocationOff,
            )
        val attribution =
            ServerDefaults.lists
                .mapStyles(darkTheme = false)
                .first()
                .attribution
        compose.setContent {
            PubkyMapsTheme {
                LockedGuidanceContent(
                    guidance = ui,
                    attribution = attribution,
                    notice = guidanceNotice(offline = true, emptySet(), emptySet(), PositionTrouble.LocationOff, troubleFixable = false),
                    onRequestUnlock = { unlockCount += 1 },
                ) {
                    Box(Modifier.fillMaxSize())
                }
            }
        }
        compose.waitForIdle()

        // Visible guidance controls work and show on screen.
        compose.onNodeWithText("Turn right onto Bahnhofstrasse.").assertIsDisplayed()
        compose.onNodeWithText("Arrive at 12:05").assertIsDisplayed()
        compose.onNodeWithText("End").assertIsDisplayed()
        compose.onNodeWithContentDescription("Re-centre").assertIsDisplayed().performClick()
        assertTrue(recentered)
        compose.onNodeWithContentDescription("Voice guidance").assertIsDisplayed().performClick()
        assertFalse(voiceOn)

        // Attribution chip is passive (cannot open Map data) and notice has no settings/offline action buttons.
        compose.onNodeWithContentDescription("Map data:", substring = true).assertIsNotEnabled()
        compose.onNodeWithText("The map can't follow you: location is off").assertIsDisplayed()
        assertTrue(compose.onAllNodesWithText("Turn on").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Allow").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Offline maps").fetchSemanticsNodes().isEmpty())

        // No Search along route, Stops ahead, Skip stop, Add stop, Settings, You, or Account controls.
        assertTrue(compose.onAllNodesWithText("Stops ahead").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Skip stop").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Add stop").fetchSemanticsNodes().isEmpty())
        assertTrue(compose.onAllNodesWithText("Settings").fetchSemanticsNodes().isEmpty())

        // System Back only requests unlock and never ends guidance.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        assertEquals(1, unlockCount)
        assertTrue(directions.directions.value?.guiding == true)

        // End stops guidance.
        compose.onNodeWithText("End").performClick()
        compose.waitForIdle()
        assertFalse(directions.directions.value?.guiding == true)
    }
}

@Implements(className = "android.os.SystemVibrator")
class CountingShadowSystemVibrator : ShadowSystemVibrator() {
    @Implementation
    override fun vibrate(
        uid: Int,
        opPkg: String?,
        vibe: Any?,
        reason: String?,
        attributes: Any?,
    ) {
        vibrateCount += 1
        super.vibrate(uid, opPkg, vibe, reason, attributes)
    }

    @Implementation
    override fun vibrate(
        uid: Int,
        opPkg: String?,
        effect: VibrationEffect?,
        reason: String?,
        attributes: AudioAttributes?,
    ) {
        vibrateCount += 1
        super.vibrate(uid, opPkg, effect, reason, attributes)
    }

    @Implementation
    override fun vibrate(
        uid: Int,
        opPkg: String?,
        milliseconds: Long,
        attributes: AudioAttributes?,
    ) {
        vibrateCount += 1
        super.vibrate(uid, opPkg, milliseconds, attributes)
    }

    @Implementation
    override fun vibrate(
        uid: Int,
        opPkg: String?,
        pattern: LongArray?,
        repeat: Int,
        attributes: AudioAttributes?,
    ) {
        vibrateCount += 1
        super.vibrate(uid, opPkg, pattern, repeat, attributes)
    }

    companion object {
        var vibrateCount: Int = 0
    }
}
