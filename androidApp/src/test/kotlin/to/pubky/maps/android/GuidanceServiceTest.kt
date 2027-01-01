package to.pubky.maps.android

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Looper
import android.speech.tts.TextToSpeech
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock
import org.robolectric.shadows.ShadowTextToSpeech
import org.w3c.dom.Element
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceNotificationContent
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitLeg
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitPlan
import to.pubky.maps.routing.TransitPlanAnswer
import to.pubky.maps.routing.TransitRouting
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.routing.hasArrived
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Background guidance service, notification, first-Start permission prompt, and LocationManager
 * wiring (including approximate-only location and GrapheneOS/AOSP location providers).
 */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class)
class GuidanceServiceTest {
    private val context: Application = RuntimeEnvironment.getApplication()
    private val askedFile = File(context.noBackupFilesDir, "guidance-notifications-asked")
    private val origin = GeoPoint(47.3769, 8.5417)
    private val mid = GeoPoint(47.3755, 8.5425)
    private val dest = GeoPoint(47.3702, 8.5450)
    private lateinit var testScope: CoroutineScope

    /** No activity started: the app is in the background. */
    private val background = MutableStateFlow(false)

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

    private fun sampleRoute(): Route =
        Route(
            seconds = 300.0,
            meters = 1400.0,
            points = listOf(origin, mid, dest),
            steps =
                listOf(
                    RouteStep(
                        instruction = "Drive south.",
                        meters = 200.0,
                        seconds = 30.0,
                        turn = Turn.Depart,
                        at = origin,
                        shapeIndex = 0,
                    ),
                    RouteStep(
                        instruction = "Turn right onto Museumstrasse.",
                        meters = 1000.0,
                        seconds = 220.0,
                        turn = Turn.Right,
                        at = mid,
                        shapeIndex = 1,
                    ),
                    RouteStep(
                        instruction = "Arrive at Kunsthaus Zurich.",
                        meters = 0.0,
                        seconds = 0.0,
                        turn = Turn.Arrive,
                        at = dest,
                        shapeIndex = 2,
                    ),
                ),
        )

    @Before
    fun setUp() {
        askedFile.delete()
        testScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    }

    @After
    fun tearDown() {
        GuidanceService.testRuntime = null
        GuidanceService.serviceDispatcher = null
        GuidanceService.startForegroundForTest = null
        GuidanceService.requestLocationUpdatesForTest = null
        askedFile.delete()
        testScope.cancel()
    }

    @Test
    fun manifestDeclaresLocationForegroundServiceWithoutBackgroundLocation() {
        val manifest = File("src/main/AndroidManifest.xml")
        assertTrue(manifest.exists())
        val doc = DocumentBuilderFactory.newInstance().newDocumentBuilder().parse(manifest)
        val permissions =
            (0 until doc.getElementsByTagName("uses-permission").length)
                .map { (doc.getElementsByTagName("uses-permission").item(it) as Element).getAttribute("android:name") }
                .toSet()
        assertTrue(Manifest.permission.FOREGROUND_SERVICE in permissions)
        assertTrue(Manifest.permission.FOREGROUND_SERVICE_LOCATION in permissions)
        assertTrue(Manifest.permission.POST_NOTIFICATIONS in permissions)
        assertFalse("Must never request background location", Manifest.permission.ACCESS_BACKGROUND_LOCATION in permissions)

        val services = doc.getElementsByTagName("service")
        val guidanceService =
            (0 until services.length)
                .map { services.item(it) as Element }
                .firstOrNull { it.getAttribute("android:name") == ".android.GuidanceService" }
        assertNotNull(guidanceService)
        assertEquals("false", guidanceService!!.getAttribute("android:exported"))
        assertEquals("location", guidanceService.getAttribute("android:foregroundServiceType"))
    }

    @Test
    fun notificationIsQuietOngoingWithNextTurnArrivalEndAndOpenAction() {
        GuidanceService.ensureChannel(context)
        val manager = context.getSystemService(NotificationManager::class.java)
        val channel = manager.getNotificationChannel(GuidanceService.CHANNEL_ID)
        assertNotNull(channel)
        assertEquals(NotificationManager.IMPORTANCE_LOW, channel.importance)

        val notification =
            GuidanceService.buildNotification(
                context,
                GuidanceNotificationContent("150 m · Turn right onto Museumstrasse.", "Arrive at 14:32 · 5 min · 1.4 km"),
            )
        val extras = notification.extras
        assertEquals("150 m · Turn right onto Museumstrasse.", extras.getString(Notification.EXTRA_TITLE))
        assertEquals("Arrive at 14:32 · 5 min · 1.4 km", extras.getString(Notification.EXTRA_TEXT))
        assertTrue((notification.flags and Notification.FLAG_ONGOING_EVENT) != 0)
        assertEquals(Notification.CATEGORY_NAVIGATION, notification.category)
        assertEquals(Notification.VISIBILITY_PRIVATE, notification.visibility)
        val publicVersion = notification.publicVersion
        assertNotNull("Lock-screen public version must hide destination and streets", publicVersion)
        assertEquals("Turn-by-turn guidance", publicVersion!!.extras.getString(Notification.EXTRA_TITLE))
        assertNull(publicVersion.extras.getString(Notification.EXTRA_TEXT))
        assertNotNull(notification.contentIntent)
        val contentIntent = shadowOf(notification.contentIntent).savedIntent
        assertEquals(GuidanceService.ACTION_OPEN_GUIDANCE, contentIntent.action)
        var reopened = false
        assertTrue(dispatchGuidanceNotificationIntent(contentIntent) { reopened = true })
        assertTrue(reopened)
        assertFalse(dispatchGuidanceNotificationIntent(Intent(Intent.ACTION_VIEW)) { reopened = false })
        assertTrue(reopened)
        assertEquals(1, notification.actions.size)
        assertEquals("End", notification.actions[0].title.toString())
        val endIntent = shadowOf(notification.actions[0].actionIntent).savedIntent
        assertEquals(GuidanceService.ACTION_END, endIntent.action)
    }

    @Test
    fun notificationPermissionIsAskedOnlyOnFirstStartAndProceedsEvenIfRefused() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        var askCalls = 0
        runtime.bindPermissionRequester(restored = true) { onResult ->
            askCalls += 1
            // Simulate user refusing POST_NOTIFICATIONS: callback still invokes onResult.
            onResult()
        }
        assertEquals(0, askCalls)
        assertFalse(askedFile.exists())

        var startedFirst = false
        runtime.prepareStart { startedFirst = true }
        assertEquals(1, askCalls)
        assertTrue("Guidance must still start when notifications are refused", startedFirst)
        assertTrue(askedFile.exists())

        var startedSecond = false
        runtime.prepareStart { startedSecond = true }
        assertEquals("Never ask again on subsequent Starts", 1, askCalls)
        assertTrue(startedSecond)
    }

    @Test
    fun rapidSecondStartWhilePermissionPendingDoesNotBypassPrompt() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        var pendingComplete: (() -> Unit)? = null
        var askCalls = 0
        runtime.bindPermissionRequester(restored = true) { complete ->
            askCalls += 1
            pendingComplete = complete
        }

        var firstStarted = false
        var secondStarted = false
        runtime.prepareStart { firstStarted = true }
        runtime.prepareStart { secondStarted = true }
        assertEquals(1, askCalls)
        assertFalse("First start waits for prompt answer", firstStarted)
        assertFalse("Second tap while prompt is open must not bypass prompt", secondStarted)

        pendingComplete?.invoke()
        assertTrue(firstStarted)
        assertFalse(secondStarted)
    }

    @Test
    fun onServiceStoppedClearsSpeechAndAllowsRecoveryAfterArrivalOrUnexpectedStop() =
        runTest {
            shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            var startCount = 0
            val routing = Routing { _, _ -> RouteAnswer.Found(sampleRoute(), "s") }
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = testDispatcher
            val directions = DirectionsController(routing, backgroundScope, work = testDispatcher)
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")

            val runtime =
                AndroidGuidanceRuntime(
                    application = context,
                    directions = directions,
                    settings = FakeSettingsRepository(),
                    mainScope = backgroundScope,
                    ioScope = backgroundScope,
                    startService = {
                        startCount += 1
                        true
                    },
                    isAppForeground = MutableStateFlow(true),
                )
            runtime.start()
            runCurrent()
            assertEquals(1, startCount)
            assertTrue(runtime.speechOwned.value)

            // Arriving stops service + clears speechOwned/locationActive without stale true flags.
            directions.guide(dest, 5.0)
            runCurrent()
            assertTrue(directions.directions.value?.hasArrived == true)
            runtime.setLocationActive(true)
            runtime.setSpeakerAvailable(true)
            runtime.onServiceStopped()
            assertFalse(runtime.locationActive.value)
            assertFalse(runtime.speechOwned.value)
            assertNull(runtime.speakerAvailable.value)

            // Moving >25 m from destination after arrival re-arms service.
            directions.guide(origin, 5.0)
            runCurrent()
            assertEquals(2, startCount)
            assertTrue(runtime.speechOwned.value)
        }

    @Test
    fun disabledNetworkProviderFallsBackToFusedForCoarseOnlyLocation() {
        val lm = context.getSystemService(LocationManager::class.java)
        val shadowLm = shadowOf(lm)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
        shadowLm.setProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)

        val fixes = mutableListOf<GeoPoint>()
        val monitor =
            GuidanceLocationMonitor(context) { pt, _, _, _ ->
                fixes += pt
                true
            }
        assertTrue(monitor.start())
        shadowLm.simulateLocation(
            Location(LocationManager.FUSED_PROVIDER).apply {
                latitude = 47.3762
                longitude = 8.5422
                accuracy = 1200f
                time = 1_000_000L
                elapsedRealtimeNanos = 1_000_000_000L
            },
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(GeoPoint(47.3762, 8.5422)), fixes)
        monitor.stop()
    }

    @Test
    fun notificationPermissionIsNotAskedWhenAlreadyGranted() {
        shadowOf(context).grantPermissions(Manifest.permission.POST_NOTIFICATIONS)
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        var askCalls = 0
        runtime.bindPermissionRequester(restored = true) { onResult ->
            askCalls += 1
            onResult()
        }
        var started = false
        runtime.prepareStart { started = true }
        assertEquals(0, askCalls)
        assertTrue(started)
    }

    @Test
    fun locationMonitorSupportsFineAndApproximateOnlyWithoutPlayServices() {
        val lm = context.getSystemService(LocationManager::class.java)
        val shadowLm = shadowOf(lm)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)

        val coarseProvider =
            if (LocationManager.NETWORK_PROVIDER in lm.allProviders) {
                LocationManager.NETWORK_PROVIDER
            } else {
                LocationManager.FUSED_PROVIDER
            }
        shadowLm.setProviderEnabled(coarseProvider, true)
        val fixes = mutableListOf<GeoPoint>()
        // Approximate-only location (no FINE): must register network/fused without touching GPS or throwing.
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        val coarseMonitor =
            GuidanceLocationMonitor(context) { pt, _, _, _ ->
                fixes += pt
                true
            }
        assertTrue(coarseMonitor.start())
        shadowLm.simulateLocation(
            Location(coarseProvider).apply {
                latitude = 47.3760
                longitude = 8.5420
                accuracy = 1500f
                time = 1_000_000L
                elapsedRealtimeNanos = 1_000_000_000L
            },
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(GeoPoint(47.3760, 8.5420)), fixes)
        coarseMonitor.stop()

        // Fine location: registers GPS provider directly via Android LocationManager (works on GrapheneOS).
        fixes.clear()
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val fineMonitor =
            GuidanceLocationMonitor(context) { pt, _, _, _ ->
                fixes += pt
                true
            }
        assertTrue(fineMonitor.start())
        shadowLm.simulateLocation(
            Location(LocationManager.GPS_PROVIDER).apply {
                latitude = 47.3755
                longitude = 8.5425
                accuracy = 5f
                time = 1_005_000L
                elapsedRealtimeNanos = 5_000_000_000L
            },
        )
        shadowOf(Looper.getMainLooper()).idle()
        assertEquals(listOf(GeoPoint(47.3755, 8.5425)), fixes)
        fineMonitor.stop()
    }

    @Test
    fun serviceReroutesOnOffRouteFixesSpeaksTurnsAndStopsOnEndAndTaskRemoved() =
        runTest(UnconfinedTestDispatcher()) {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val lm = context.getSystemService(LocationManager::class.java)
            val shadowLm = shadowOf(lm)
            shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            ShadowTextToSpeech.addLanguageAvailability(Locale.US)

            val reroutedCalls = mutableListOf<GeoPoint>()
            val reroute =
                Route(
                    seconds = 240.0,
                    meters = 1100.0,
                    points = listOf(GeoPoint(47.3800, 8.5300), mid, dest),
                    steps =
                        listOf(
                            RouteStep(
                                instruction = "Head east.",
                                meters = 300.0,
                                seconds = 40.0,
                                turn = Turn.Depart,
                                at = GeoPoint(47.3800, 8.5300),
                                shapeIndex = 0,
                            ),
                            RouteStep(
                                instruction = "Turn left onto Seilergraben.",
                                meters = 800.0,
                                seconds = 200.0,
                                turn = Turn.Left,
                                at = mid,
                                shapeIndex = 1,
                            ),
                            RouteStep(instruction = "Arrive.", meters = 0.0, seconds = 0.0, turn = Turn.Arrive, at = dest, shapeIndex = 2),
                        ),
                )
            val routing =
                Routing { points, _ ->
                    if (points.first() == origin) {
                        RouteAnswer.Found(sampleRoute(), "s")
                    } else {
                        reroutedCalls += points.first()
                        RouteAnswer.Found(reroute, "s")
                    }
                }
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = testDispatcher
            val directions = DirectionsController(routing, backgroundScope, work = testDispatcher)
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")

            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime

            val controller =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            val service = controller.create().startCommand(0, 0).get()
            runCurrent()

            val shadowService = shadowOf(service)
            assertNotNull("Service must enter foreground", shadowService.lastForegroundNotification)
            assertEquals(ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION, service.foregroundServiceType)
            assertTrue(runtime.locationActive.value)

            // Initialize TextToSpeech so prompts speak in background.
            val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            tts.onInitListener.onInit(TextToSpeech.SUCCESS)
            runCurrent()
            assertTrue(tts.spokenTextList.isNotEmpty())
            assertEquals(true, runtime.speakerAvailable.value)

            // Deliver two off-route fixes via LocationManager while screen is off/backgrounded.
            shadowLm.simulateLocation(
                Location(LocationManager.GPS_PROVIDER).apply {
                    latitude = 47.3800
                    longitude = 8.5300
                    accuracy = 5f
                    time = 10_000L
                    elapsedRealtimeNanos = 10_000_000_000L
                },
            )
            shadowLm.simulateLocation(
                Location(LocationManager.GPS_PROVIDER).apply {
                    latitude = 47.3800
                    longitude = 8.5300
                    accuracy = 5f
                    time = 12_000L
                    elapsedRealtimeNanos = 12_000_000_000L
                },
            )
            shadowOf(Looper.getMainLooper()).idle()
            runCurrent()

            assertTrue("Off-route fixes must trigger reroute in background", reroutedCalls.isNotEmpty())
            assertEquals(reroute, (directions.directions.value?.status as? to.pubky.maps.routing.RouteStatus.Found)?.route)

            // Tapping End action stops guidance and stops service + notification.
            val endIntent = Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_END)
            service.onStartCommand(endIntent, 0, 1)
            runCurrent()
            assertFalse(directions.directions.value?.guiding ?: false)
            assertFalse(runtime.locationActive.value)
            assertTrue(shadowService.isStoppedBySelf)
            assertTrue(shadowService.isForegroundStopped)
            controller.destroy()

            // Verify arrival also stops the service after arrival prompt is spoken.
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")
            val arrivalController =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            val arrivalService = arrivalController.create().startCommand(0, 0).get()
            runCurrent()
            val arrivalTts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
            arrivalTts.onInitListener.onInit(TextToSpeech.SUCCESS)
            runCurrent()

            shadowLm.simulateLocation(
                Location(LocationManager.GPS_PROVIDER).apply {
                    latitude = dest.lat
                    longitude = dest.lon
                    accuracy = 5f
                    time = 20_000L
                    elapsedRealtimeNanos = 20_000_000_000L
                },
            )
            shadowOf(Looper.getMainLooper()).idle()
            runCurrent()
            assertTrue(directions.directions.value?.hasArrived == true)
            assertFalse("Location updates must stop immediately on arrival", runtime.locationActive.value)
            // Finish speaking the arrival utterance so awaitIdle completes.
            arrivalTts.utteranceProgressListener.onDone("guidance-0-2")
            runCurrent()
            assertTrue("Service must stop itself once arrival speech finishes", shadowOf(arrivalService).isStoppedBySelf)
            assertTrue(shadowOf(arrivalService).isForegroundStopped)
            arrivalController.destroy()

            // Verify onTaskRemoved (app swiped away) ends guidance and stops service.
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")
            val swipeController =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            val swipeService = swipeController.create().startCommand(0, 0).get()
            runCurrent()
            swipeService.onTaskRemoved(Intent(Intent.ACTION_MAIN))
            runCurrent()
            assertFalse(directions.directions.value?.guiding ?: false)
            assertTrue(shadowOf(swipeService).isStoppedBySelf)
            assertTrue(shadowOf(swipeService).isForegroundStopped)
            swipeController.destroy()
        }

    @Test
    fun staleServiceDestroyDoesNotWipeActiveSessionOrCancelNewNotification() =
        runTest(UnconfinedTestDispatcher()) {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val lm = context.getSystemService(LocationManager::class.java)
            shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            val routing = Routing { _, _ -> RouteAnswer.Found(sampleRoute(), "s") }
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = testDispatcher
            val directions = DirectionsController(routing, backgroundScope, work = testDispatcher)
            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime

            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")
            val oldController =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            val oldService = oldController.create().startCommand(0, 0).get()
            runCurrent()

            // End guidance via notification (stopCleanly), leaving oldController.destroy() delayed.
            oldService.onStartCommand(Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_END), 0, 1)
            runCurrent()

            // Start a second guidance session on a new service before AMS delivers onDestroy() to oldService.
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")
            val newController =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            newController.create().startCommand(0, 0).get()
            runCurrent()

            val nm = context.getSystemService(NotificationManager::class.java)
            assertTrue(runtime.speechOwned.value)
            assertTrue(runtime.locationActive.value)
            assertTrue(nm.activeNotifications.any { it.id == GuidanceService.NOTIFICATION_ID })

            // Late onDestroy of the superseded service must not wipe the new session or cancel its notification.
            oldController.destroy()
            assertTrue("New session must retain speech ownership", runtime.speechOwned.value)
            assertTrue("New session must keep background location active", runtime.locationActive.value)
            assertTrue(
                "New session notification must remain posted",
                nm.activeNotifications.any { it.id == GuidanceService.NOTIFICATION_ID },
            )
            newController.destroy()
        }

    @Suppress("DEPRECATION") // Robolectric ShadowLocationManager exposes registered listeners via a deprecated property.
    @Test
    fun locationListenersDeclareOnProviderEnabledAndDisabledForApi26To28() {
        val lm = context.getSystemService(LocationManager::class.java)
        val shadowLm = shadowOf(lm)
        shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)

        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val fineMonitor = GuidanceLocationMonitor(context) { _, _, _, _ -> true }
        assertTrue(fineMonitor.start())
        val fineListeners = shadowLm.locationUpdateListeners
        assertTrue(fineListeners.isNotEmpty())
        for (listener in fineListeners) {
            listener::class.java.getDeclaredMethod("onProviderEnabled", String::class.java)
            listener::class.java.getDeclaredMethod("onProviderDisabled", String::class.java)
            listener.onProviderDisabled(LocationManager.GPS_PROVIDER)
            listener.onProviderEnabled(LocationManager.GPS_PROVIDER)
        }
        fineMonitor.stop()

        shadowOf(context).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)
        val coarseMonitor = GuidanceLocationMonitor(context) { _, _, _, _ -> true }
        assertTrue(coarseMonitor.start())
        val coarseListeners = shadowLm.locationUpdateListeners
        assertTrue(coarseListeners.isNotEmpty())
        for (listener in coarseListeners) {
            listener::class.java.getDeclaredMethod("onProviderEnabled", String::class.java)
            listener::class.java.getDeclaredMethod("onProviderDisabled", String::class.java)
            listener.onProviderDisabled(LocationManager.NETWORK_PROVIDER)
            listener.onProviderEnabled(LocationManager.NETWORK_PROVIDER)
        }
        coarseMonitor.stop()
    }

    @Test
    fun destroyedActivityClearsPendingNotificationPromptSoLaterStartWorks() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        val destroyedScreen: PermissionRequester = { /* destroyed before result arrives */ }
        runtime.bindPermissionRequester(restored = true, requester = destroyedScreen)

        var firstReady = false
        runtime.prepareStart { firstReady = true }
        assertFalse(firstReady)

        // Activity destroyed/disposed while permission dialog was open.
        runtime.unbindPermissionRequester(destroyedScreen)

        var secondAskCalls = 0
        var secondReady = false
        runtime.bindPermissionRequester(restored = true) { onResult ->
            secondAskCalls += 1
            onResult()
        }
        runtime.prepareStart { secondReady = true }
        assertTrue("Later Start after Activity destruction must proceed instead of hanging", secondReady)
    }

    @Test
    fun oldScreenDisposedAfterANewerOneBoundLeavesTheNewerRequesterAndItsStart() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        var oldAskCalls = 0
        val oldScreen: PermissionRequester = { oldAskCalls += 1 }
        runtime.bindPermissionRequester(restored = true, requester = oldScreen)
        var newAnswer: (() -> Unit)? = null
        var newAskCalls = 0
        runtime.bindPermissionRequester(restored = true) { onResult ->
            newAskCalls += 1
            newAnswer = onResult
        }

        // The old composition goes last, finishing: it must not unbind the newer screen.
        runtime.unbindPermissionRequester(oldScreen, preservePending = false, answerCanReturn = false)

        var started = false
        runtime.prepareStart { started = true }
        assertEquals("The first Start asks on the newer screen", 1, newAskCalls)
        assertEquals(0, oldAskCalls)
        assertFalse("Guidance waits for the answer", started)

        newAnswer?.invoke()
        assertTrue("The newer screen's answer starts guidance", started)
    }

    @Test
    fun oldScreenFinishingAfterANewerOneBoundDropsTheStartItsOwnQuestionHeld() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        val oldScreen: PermissionRequester = { /* its question is open; it finishes before answering */ }
        runtime.bindPermissionRequester(restored = true, requester = oldScreen)
        var firstStarted = false
        runtime.prepareStart { firstStarted = true }
        var newAskCalls = 0
        runtime.bindPermissionRequester(restored = false) { newAskCalls += 1 }

        // The old screen finishes last: its question never gets an answer, so its Start goes.
        runtime.unbindPermissionRequester(oldScreen, preservePending = false, answerCanReturn = false)

        var secondStarted = false
        runtime.prepareStart { secondStarted = true }
        assertFalse(firstStarted)
        assertEquals("Asked once per install: the later Start is not asked again", 0, newAskCalls)
        assertTrue("A later Start is not blocked by the old screen's open question", secondStarted)
    }

    @Test
    fun recreatedScreenFinishingAfterANewerOneBoundDropsTheStartOfTheQuestionItTookOver() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        val askingScreen: PermissionRequester = { /* shows the question */ }
        runtime.bindPermissionRequester(restored = true, requester = askingScreen)
        var firstStarted = false
        runtime.prepareStart { firstStarted = true }
        // A theme change recreates the screen while the question is open; the restored one gets its answer.
        runtime.unbindPermissionRequester(askingScreen, preservePending = true)
        val recreatedScreen: PermissionRequester = { /* restored, holds the launcher */ }
        runtime.bindPermissionRequester(restored = true, requester = recreatedScreen)
        // The task is swiped away and the app opened again: a fresh screen binds before the recreated one goes.
        runtime.bindPermissionRequester(restored = false) { }
        runtime.unbindPermissionRequester(recreatedScreen, preservePending = false, answerCanReturn = false)

        var secondStarted = false
        runtime.prepareStart { secondStarted = true }
        assertFalse(firstStarted)
        assertTrue("A later Start is not blocked by the question no screen can answer", secondStarted)
    }

    @Test
    fun restoredScreenBindingBeforeTheAskingOneWentTakesTheQuestionOverSoItsLateFinishFreesLaterStarts() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        val askingScreen: PermissionRequester = { /* shows the question */ }
        runtime.bindPermissionRequester(restored = true, requester = askingScreen)
        var firstStarted = false
        runtime.prepareStart { firstStarted = true }
        // The restored screen binds before the asking one is disposed; the asking one then goes, not finishing.
        val restoredScreen: PermissionRequester = { /* restored, holds the launcher */ }
        runtime.bindPermissionRequester(restored = true, requester = restoredScreen)
        runtime.unbindPermissionRequester(askingScreen, preservePending = false, answerCanReturn = true)
        // The task is swiped away and the app opened again: a fresh screen binds before the restored one goes.
        var freshAskCalls = 0
        runtime.bindPermissionRequester(restored = false) { freshAskCalls += 1 }
        runtime.unbindPermissionRequester(restoredScreen, preservePending = false, answerCanReturn = false)

        var secondStarted = false
        runtime.prepareStart { secondStarted = true }
        assertFalse(firstStarted)
        assertEquals("Asked once per install: the later Start is not asked again", 0, freshAskCalls)
        assertTrue("A Start on the fresh screen is not blocked by the question no screen can answer", secondStarted)
    }

    @Test
    fun answerReachingTheRestoredScreenThatBoundBeforeTheAskingOneWentStartsGuidanceOnce() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        var askCalls = 0
        val askingScreen: PermissionRequester = { askCalls += 1 }
        runtime.bindPermissionRequester(restored = true, requester = askingScreen)
        var starts = 0
        runtime.prepareStart { starts += 1 }
        var restoredAskCalls = 0
        runtime.bindPermissionRequester(restored = true) { restoredAskCalls += 1 }
        runtime.unbindPermissionRequester(askingScreen, preservePending = false, answerCanReturn = true)
        assertEquals("Guidance waits for the answer", 0, starts)

        // The restored screen's launcher gets the answer. A guard: a takeover must not drop the
        // Start when the asking screen goes without finishing.
        runtime.completePermissionRequest()
        runtime.completePermissionRequest()
        assertEquals("The answer starts guidance once", 1, starts)
        assertEquals("The question is shown once", 1, askCalls)
        assertEquals(0, restoredAskCalls)
    }

    @Test
    fun askingScreenFinishingAfterARestoredOneTookTheQuestionOverDropsItsStart() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        val askingScreen: PermissionRequester = { /* shows the question */ }
        runtime.bindPermissionRequester(restored = true, requester = askingScreen)
        var firstStarted = false
        runtime.prepareStart { firstStarted = true }
        var restoredAskCalls = 0
        runtime.bindPermissionRequester(restored = true) { restoredAskCalls += 1 }
        // Android sends the answer to the asking activity or its recreation only: finishing, it gets none.
        runtime.unbindPermissionRequester(askingScreen, preservePending = false, answerCanReturn = false)

        var secondStarted = false
        runtime.prepareStart { secondStarted = true }
        assertFalse(firstStarted)
        assertEquals("Asked once per install: the later Start is not asked again", 0, restoredAskCalls)
        assertTrue("A later Start on the restored screen is not blocked by a question no screen can answer", secondStarted)
    }

    @Test
    fun constructingRuntimeDoesNotTouchNoBackupFilesDirOnCallerThread() {
        var dirCalls = 0
        val trackedApp =
            object : Application() {
                init {
                    attachBaseContext(context)
                }

                override fun getNoBackupFilesDir(): File {
                    dirCalls += 1
                    return context.noBackupFilesDir
                }
            }
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(
                application = trackedApp,
                directions = directions,
                settings = FakeSettingsRepository(),
                mainScope = testScope,
                ioScope = testScope,
                isAppForeground = background,
            )
        assertEquals("Runtime construction must not stat noBackupFilesDir on main thread", 0, dirCalls)

        runtime.start()
        assertEquals("start() reads askedFile on ioScope", 1, dirCalls)
    }

    @Test
    fun coldStartPrepareStartAwaitsInitialAskedFileReadBeforePromptingAgain() =
        runTest {
            askedFile.writeText("1")
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
            val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            try {
                val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope)
                val runtime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = MutableStateFlow(true),
                    )
                var askCalls = 0
                runtime.bindPermissionRequester(restored = true) { onResult ->
                    askCalls += 1
                    onResult()
                }
                runtime.start()

                var started = false
                // User taps Start before ioScope finishes reading askedFile.
                runtime.prepareStart { started = true }
                assertEquals("Must not re-prompt before initial askedFile read completes", 0, askCalls)

                runCurrent()
                assertEquals("Must never re-prompt when askedFile already existed on disk", 0, askCalls)
                assertTrue("Start must run once initial askedFile read confirms already asked", started)
            } finally {
                mainScope.cancel()
                ioScope.cancel()
            }
        }

    @Test
    fun coldStartPrepareStartDropsPendingStartWhenAppMovesToBackgroundBeforeAskedFileReadCompletes() =
        runTest {
            // (a) askedFile missing: leaving before askedLoad finishes drops Start without prompting unseen.
            assertFalse(askedFile.exists())
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
            val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            try {
                val foreground = MutableStateFlow(true)
                val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope)
                val runtime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = foreground,
                    )
                var askCalls = 0
                runtime.bindPermissionRequester(restored = true) { onResult ->
                    askCalls += 1
                    onResult()
                }
                runtime.start()

                var firstStarted = false
                runtime.prepareStart { firstStarted = true }
                foreground.value = false
                runCurrent()

                assertEquals("Must not ask permission unseen after app moved to background", 0, askCalls)
                assertFalse("Must not start guidance in the background", firstStarted)
                assertFalse("Must not mark askedFile when prompt was never shown", askedFile.exists())

                // Returning to foreground allows a fresh Start tap to prompt once and proceed.
                foreground.value = true
                var secondStarted = false
                runtime.prepareStart { secondStarted = true }
                runCurrent()
                assertEquals(1, askCalls)
                assertTrue(secondStarted)
                assertTrue(askedFile.exists())

                // (b) askedFile already present: leaving before askedLoad finishes still drops Start.
                val secondRuntime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = foreground,
                    )
                var alreadyAskedStarted = false
                secondRuntime.start()
                secondRuntime.prepareStart { alreadyAskedStarted = true }
                foreground.value = false
                runCurrent()
                assertFalse("Must not runStartReady in background even when askedFile existed", alreadyAskedStarted)

                foreground.value = true
                var foregroundRetryStarted = false
                secondRuntime.prepareStart { foregroundRetryStarted = true }
                assertTrue("Returning to foreground must not leave notificationsPromptPending stuck", foregroundRetryStarted)

                // (c) bindPermissionRequester invoked while backgrounded drops recreated pending Start cleanly.
                val thirdFile = askedFile
                thirdFile.delete()
                val thirdRuntime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = foreground,
                    )
                var bgRecreatedAskCalls = 0
                var bgRecreatedStarted = false
                val oldScreen: PermissionRequester = { _ -> bgRecreatedAskCalls += 1 }
                thirdRuntime.bindPermissionRequester(restored = true, requester = oldScreen)
                thirdRuntime.start()
                thirdRuntime.prepareStart { bgRecreatedStarted = true }
                foreground.value = false
                thirdRuntime.unbindPermissionRequester(oldScreen, preservePending = true)
                runCurrent()
                thirdRuntime.bindPermissionRequester(restored = true) { onResult ->
                    bgRecreatedAskCalls += 1
                    onResult()
                }
                assertEquals("Must not prompt when recreated Activity binds while backgrounded", 0, bgRecreatedAskCalls)
                assertFalse("Must not start guidance when recreated Activity binds while backgrounded", bgRecreatedStarted)

                foreground.value = true
                var afterBgRecreatedStarted = false
                thirdRuntime.prepareStart { afterBgRecreatedStarted = true }
                runCurrent()
                assertEquals(1, bgRecreatedAskCalls)
                assertTrue(afterBgRecreatedStarted)
            } finally {
                mainScope.cancel()
                ioScope.cancel()
            }
        }

    @Test
    fun findActivityReturnsActivityThroughContextWrapperAndNullForEmptyWrapper() {
        assertNull(ContextWrapper(null).findActivity())
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            assertEquals(activity, ContextWrapper(activity).findActivity())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun configurationChangeRecreationWhilePermissionPromptIsPendingPreservesStart() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(
                application = context,
                directions = directions,
                settings = FakeSettingsRepository(),
                mainScope = testScope,
                ioScope = testScope,
                isAppForeground = background,
            )
        // One content for both activities, as MainActivity has: the saved screen state comes back.
        val content: @Composable () -> Unit = { BindGuidanceNotificationPermission(runtime) }
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            controller.get().setContent(content = content)
            shadowOf(Looper.getMainLooper()).idle()

            var started = false
            runtime.prepareStart { started = true }
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Start waits for permission dialog answer", started)

            // Dark-mode / font-scale / locale change recreates Activity while system dialog is open.
            controller.recreate()
            shadowOf(Looper.getMainLooper()).idle()
            controller.get().setContent(content = content)
            shadowOf(Looper.getMainLooper()).idle()

            assertFalse("Start must still wait for permission dialog answer after recreation", started)
            runtime.completePermissionRequest()
            assertTrue("Pending Start must survive configuration-change recreation", started)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun activityDestroyedForMemoryWhileNotificationDialogIsOpenStillStartsOnTheAnswer() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        // One content for both activities, as MainActivity has: the restored launcher keeps its key.
        val content: @Composable () -> Unit = { BindGuidanceNotificationPermission(runtime) }
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        first.get().setContent(content = content)
        shadowOf(Looper.getMainLooper()).idle()

        var started = false
        runtime.prepareStart { started = true }
        shadowOf(Looper.getMainLooper()).idle()
        val asked = shadowOf(first.get()).lastRequestedPermission
        assertNotNull("First Start shows the notification question", asked)
        assertFalse("Start waits for the answer", started)

        // Android destroys the activity behind the dialog for memory ("Don't keep activities"):
        // not finishing, no configuration change.
        val saved = Bundle()
        first
            .pause()
            .stop()
            .saveInstanceState(saved)
            .destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(first.get().isFinishing)
        assertFalse(first.get().isChangingConfigurations)

        // As on a phone, the answer reaches the recreated activity before its screen is composed;
        // the restored launcher gets it once it registers.
        val second = Robolectric.buildActivity(ComponentActivity::class.java).setup(saved)
        try {
            @Suppress("DEPRECATION") // ComponentActivity hands the answer to its result registry.
            second.get().onRequestPermissionsResult(
                asked!!.requestCode,
                arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                intArrayOf(PackageManager.PERMISSION_DENIED),
            )
            assertFalse("Nothing starts before the screen is back", started)
            second.get().setContent(content = content)
            shadowOf(Looper.getMainLooper()).idle()
            assertNull("A question already answered is not asked again", shadowOf(second.get()).lastRequestedPermission)
            assertTrue("The answer to a question shown before the activity was destroyed still starts guidance", started)
        } finally {
            second.destroy()
        }
    }

    @Test
    fun activityFinishedWhileNotificationDialogIsOpenDropsStartSoALaterStartWorks() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        first.get().setContent { BindGuidanceNotificationPermission(runtime) }
        shadowOf(Looper.getMainLooper()).idle()

        var firstStarted = false
        runtime.prepareStart { firstStarted = true }
        shadowOf(Looper.getMainLooper()).idle()

        // A finished activity never gets the answer: its Start must not block the next one.
        first.get().finish()
        first.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()

        var secondStarted = false
        runtime.prepareStart { secondStarted = true }
        assertFalse(firstStarted)
        assertTrue("A later Start goes on once the finished activity's Start is dropped", secondStarted)
    }

    @Test
    fun freshActivityAfterOneDestroyedBehindTheNotificationDialogDropsItsStartSoALaterStartWorks() {
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope, isAppForeground = background)
        val content: @Composable () -> Unit = { BindGuidanceNotificationPermission(runtime) }
        val first = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        first.get().setContent(content = content)
        shadowOf(Looper.getMainLooper()).idle()

        var firstStarted = false
        runtime.prepareStart { firstStarted = true }
        shadowOf(Looper.getMainLooper()).idle()
        assertNotNull("First Start shows the notification question", shadowOf(first.get()).lastRequestedPermission)

        // Android destroys the activity behind the dialog for memory, then it never comes back:
        // the task is swiped away while the process lives, and a launcher start makes a fresh one.
        first
            .pause()
            .stop()
            .saveInstanceState(Bundle())
            .destroy()
        shadowOf(Looper.getMainLooper()).idle()
        assertFalse(first.get().isFinishing)

        val second = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            second.get().setContent(content = content)
            shadowOf(Looper.getMainLooper()).idle()
            var secondStarted = false
            runtime.prepareStart { secondStarted = true }
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("The fresh activity never gets the old question's answer", firstStarted)
            assertNull("The question was asked once already", shadowOf(second.get()).lastRequestedPermission)
            assertTrue("A Start on the fresh activity goes on", secondStarted)
        } finally {
            second.destroy()
        }
    }

    @Test
    fun coldStartPrepareStartPromptsOnceAfterMissingAskedFileReadCompletesIncludingAcrossRecreation() =
        runTest {
            assertFalse(askedFile.exists())
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
            val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            try {
                val foreground = MutableStateFlow(true)
                val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope)
                val runtime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = foreground,
                    )
                var firstAskCalls = 0
                val oldScreen: PermissionRequester = { _ -> firstAskCalls += 1 }
                runtime.bindPermissionRequester(restored = true, requester = oldScreen)
                runtime.start()

                var started = false
                runtime.prepareStart { started = true }
                assertEquals("Prompt waits until initial askedFile read finishes", 0, firstAskCalls)

                // Activity stops and recreates for config change while askedLoad finishes mid-transition.
                foreground.value = false
                runtime.unbindPermissionRequester(oldScreen, preservePending = true)
                runCurrent()

                var secondAskCalls = 0
                var completeSecond: (() -> Unit)? = null
                foreground.value = true
                runtime.bindPermissionRequester(restored = true) { complete ->
                    secondAskCalls += 1
                    completeSecond = complete
                }

                assertEquals(0, firstAskCalls)
                assertEquals("New Activity must dispatch prompt once askedLoad sees no askedFile", 1, secondAskCalls)
                assertFalse(started)

                completeSecond?.invoke()
                runCurrent()
                assertTrue(started)
                assertTrue(askedFile.exists())
            } finally {
                mainScope.cancel()
                ioScope.cancel()
            }
        }

    @Test
    fun coldStartPrepareStartDropsRecreatedPendingStartWhenAppNeverBecomesVisible() =
        runTest {
            // (a) askedFile missing: config-change recreation deferred in background drops Start past handoff.
            assertFalse(askedFile.exists())
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher(testScheduler)
            val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
            val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            try {
                val foreground = MutableStateFlow(true)
                val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope)
                val runtime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = foreground,
                    )
                var firstAskCalls = 0
                val oldScreen: PermissionRequester = { _ -> firstAskCalls += 1 }
                runtime.bindPermissionRequester(restored = true, requester = oldScreen)
                runtime.start()

                var staleStarted = false
                runtime.prepareStart { staleStarted = true }
                foreground.value = false
                runtime.unbindPermissionRequester(oldScreen, preservePending = true)
                runCurrent()

                // Recreated Activity never becomes visible while app stays backgrounded past the handoff window.
                advanceTimeBy(AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS - 1L)
                runCurrent()
                advanceTimeBy(1L)
                runCurrent()

                var returnAskCalls = 0
                foreground.value = true
                runtime.bindPermissionRequester(restored = true) { onResult ->
                    returnAskCalls += 1
                    onResult()
                }
                runCurrent()

                assertEquals(0, firstAskCalls)
                assertEquals("Must not prompt on later return after recreated host stayed backgrounded", 0, returnAskCalls)
                assertFalse("Must not fire stale Start on later return", staleStarted)
                assertFalse(askedFile.exists())

                // A fresh Start tap still prompts once and proceeds.
                var freshStarted = false
                runtime.prepareStart { freshStarted = true }
                runCurrent()
                assertEquals(1, returnAskCalls)
                assertTrue(freshStarted)
                assertTrue(askedFile.exists())

                // (b) askedFile already present: deferred recreation still drops stale Start without firing on return.
                val secondRuntime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = foreground,
                    )
                val secondOldScreen: PermissionRequester = { /* already asked */ }
                secondRuntime.bindPermissionRequester(restored = true, requester = secondOldScreen)
                secondRuntime.start()

                var secondStaleStarted = false
                secondRuntime.prepareStart { secondStaleStarted = true }
                foreground.value = false
                secondRuntime.unbindPermissionRequester(secondOldScreen, preservePending = true)
                runCurrent()
                advanceTimeBy(AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS)
                runCurrent()

                foreground.value = true
                secondRuntime.bindPermissionRequester(restored = true) { /* no-op */ }
                runCurrent()
                assertFalse("Must not silently fire stale Start on return when askedFile existed", secondStaleStarted)

                var secondFreshStarted = false
                secondRuntime.prepareStart { secondFreshStarted = true }
                assertTrue("Fresh Start tap must still work after stale pending Start was dropped", secondFreshStarted)

                // (c) Recreation completing just before the handoff timeout still preserves Start,
                // even when combine() was already collecting foreground=true before recreate() ran.
                askedFile.delete()
                val thirdIoDispatcher = StandardTestDispatcher()
                val thirdIoScope = CoroutineScope(SupervisorJob() + thirdIoDispatcher)
                val thirdRuntime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = thirdIoScope,
                        isAppForeground = foreground,
                    )
                try {
                    val thirdOldScreen: PermissionRequester = { /* disposed on recreate */ }
                    thirdRuntime.bindPermissionRequester(restored = true, requester = thirdOldScreen)
                    thirdRuntime.start()
                    // Flush start()'s combine collector while askedLoad is still paused on thirdIoScope.
                    runCurrent()

                    var thirdStarted = false
                    thirdRuntime.prepareStart { thirdStarted = true }
                    foreground.value = false
                    thirdRuntime.unbindPermissionRequester(thirdOldScreen, preservePending = true)
                    runCurrent()
                    thirdIoDispatcher.scheduler.advanceUntilIdle()
                    runCurrent()
                    advanceTimeBy(AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS - 1L)
                    runCurrent()

                    var thirdAskCalls = 0
                    foreground.value = true
                    thirdRuntime.bindPermissionRequester(restored = true) { onResult ->
                        thirdAskCalls += 1
                        onResult()
                    }
                    runCurrent()
                    assertEquals("Handoff before timeout must still prompt once", 1, thirdAskCalls)
                    assertTrue("Handoff before timeout must still start guidance", thirdStarted)
                } finally {
                    thirdIoScope.cancel()
                }
            } finally {
                mainScope.cancel()
                ioScope.cancel()
            }
        }

    @Test
    fun recreatedPendingStartIsDroppedWhenThePhoneSleptThroughTheHandoffWindow() =
        runTest {
            // delay() counts uptime, which stands still in deep sleep: a phone that sleeps inside the
            // handoff window must not ask or start guidance when the user comes back an hour later.
            // Once with the app's return seen before the recreated activity binds, once after.
            for (returnSeenFirst in listOf(true, false)) {
                askedFile.delete()
                val mainScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
                // The asked-file read waits until the old activity went, so the question is not shown to it.
                val ioDispatcher = StandardTestDispatcher()
                val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
                try {
                    var elapsed = 10_000L
                    var uptime = 5_000L
                    val foreground = MutableStateFlow(true)
                    val runtime =
                        AndroidGuidanceRuntime(
                            application = context,
                            directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope),
                            settings = FakeSettingsRepository(),
                            mainScope = mainScope,
                            ioScope = ioScope,
                            isAppForeground = foreground,
                            nowElapsedMs = { elapsed },
                            nowUptimeMs = { uptime },
                        )
                    val oldScreen: PermissionRequester = { /* disposed on recreate */ }
                    runtime.bindPermissionRequester(restored = true, requester = oldScreen)
                    runtime.start()
                    runCurrent()

                    var staleStarted = false
                    runtime.prepareStart { staleStarted = true }
                    foreground.value = false
                    runtime.unbindPermissionRequester(oldScreen, preservePending = true)
                    runCurrent()
                    ioDispatcher.scheduler.advanceUntilIdle()
                    runCurrent()

                    // Awake for 0.5 s, then an hour of deep sleep: uptime and delay() stand still.
                    advanceTimeBy(500L)
                    runCurrent()
                    uptime += 500L
                    elapsed += 500L + 3_600_000L

                    var askCalls = 0
                    foreground.value = true
                    if (returnSeenFirst) {
                        // The return alone drops it: the activity that binds after a full awake
                        // window (the timer then ran while the app was visible) finds nothing kept.
                        runCurrent()
                        advanceTimeBy(AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS)
                        runCurrent()
                        uptime += AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS
                        elapsed += AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS
                    }
                    runtime.bindPermissionRequester(restored = true) { onResult ->
                        askCalls += 1
                        onResult()
                    }
                    runCurrent()

                    assertEquals("Must not ask after the phone slept through the handoff (returnSeenFirst=$returnSeenFirst)", 0, askCalls)
                    assertFalse("Must not start guidance after the phone slept through the handoff", staleStarted)
                    ioDispatcher.scheduler.advanceUntilIdle()
                    assertFalse("The question was never shown, so it is not marked as asked", askedFile.exists())

                    var freshStarted = false
                    runtime.prepareStart { freshStarted = true }
                    runCurrent()
                    assertEquals("A new Start still asks once", 1, askCalls)
                    assertTrue(freshStarted)
                } finally {
                    mainScope.cancel()
                    ioScope.cancel()
                }
            }
        }

    @Test
    fun recreatedPendingStartIsKeptWhenTheMainThreadWasBusyPastTheHandoffWindow() =
        runTest {
            // A slow recreation holds the main thread, so delay() has not run yet when the recreated
            // activity binds; both clocks moved on (no sleep): the Start is kept and asks once.
            val mainScope = CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler))
            // The asked-file read waits until the old activity went, so the question is not shown to it.
            val ioDispatcher = StandardTestDispatcher()
            val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            try {
                var elapsed = 10_000L
                var uptime = 5_000L
                val foreground = MutableStateFlow(true)
                val runtime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope),
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = foreground,
                        nowElapsedMs = { elapsed },
                        nowUptimeMs = { uptime },
                    )
                val oldScreen: PermissionRequester = { /* disposed on recreate */ }
                runtime.bindPermissionRequester(restored = true, requester = oldScreen)
                runtime.start()
                runCurrent()

                var started = false
                runtime.prepareStart { started = true }
                foreground.value = false
                runtime.unbindPermissionRequester(oldScreen, preservePending = true)
                runCurrent()
                ioDispatcher.scheduler.advanceUntilIdle()
                runCurrent()

                elapsed += AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS + 1_000L
                uptime += AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS + 1_000L
                var askCalls = 0
                foreground.value = true
                runtime.bindPermissionRequester(restored = true) { onResult ->
                    askCalls += 1
                    onResult()
                }
                runCurrent()

                assertEquals("A Start kept across a slow recreation still asks once", 1, askCalls)
                assertTrue("A Start kept across a slow recreation still starts guidance", started)
            } finally {
                mainScope.cancel()
                ioScope.cancel()
            }
        }

    @Test
    fun coldStartPrepareStartDropsRecreatedPendingStartWhenRecreatedActivityStopsWithoutComposing() =
        runTest {
            assertFalse(askedFile.exists())
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher()
            val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
            val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            try {
                val foreground = MutableStateFlow(true)
                val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope)
                val runtime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = foreground,
                    )
                var firstAskCalls = 0
                val oldScreen: PermissionRequester = { _ -> firstAskCalls += 1 }
                runtime.bindPermissionRequester(restored = true, requester = oldScreen)
                runtime.start()
                // Flush start()'s combine collector so wasForeground == true before recreation.
                runCurrent()

                var staleStarted = false
                runtime.prepareStart { staleStarted = true }
                // Old Activity stops and destroys with config change before askedLoad finishes.
                foreground.value = false
                runtime.unbindPermissionRequester(oldScreen, preservePending = true)
                runCurrent()
                ioDispatcher.scheduler.advanceUntilIdle()
                runCurrent()

                // Recreated Activity starts, is still shown when the first window ends, and stops
                // before composing BindGuidanceNotificationPermission: the user left the app.
                foreground.value = true
                runCurrent()
                advanceTimeBy(AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS + 100L)
                runCurrent()
                foreground.value = false
                runCurrent()
                // The stop opened a window of its own.
                advanceTimeBy(AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS - 1L)
                runCurrent()
                advanceTimeBy(1L)
                runCurrent()

                // Returning later must not fire the dropped Start or prompt.
                var returnAskCalls = 0
                foreground.value = true
                runtime.bindPermissionRequester(restored = true) { onResult ->
                    returnAskCalls += 1
                    onResult()
                }
                runCurrent()

                assertEquals(0, firstAskCalls)
                assertEquals("Must drop pending Start once the recreated host stopped and stayed hidden", 0, returnAskCalls)
                assertFalse("Must not fire stale Start when returning after recreated host stopped", staleStarted)
                assertFalse(askedFile.exists())

                var freshStarted = false
                runtime.prepareStart { freshStarted = true }
                runCurrent()
                assertEquals(1, returnAskCalls)
                assertTrue(freshStarted)
            } finally {
                mainScope.cancel()
                ioScope.cancel()
            }
        }

    @Test
    fun coldStartPrepareStartKeepsPendingStartAcrossTwoQuickRecreations() =
        runTest {
            // A fold or unfold can relaunch the activity twice: the first recreated activity starts
            // and stops again without composing, the second one binds.
            assertFalse(askedFile.exists())
            val mainDispatcher = StandardTestDispatcher(testScheduler)
            val ioDispatcher = StandardTestDispatcher()
            val mainScope = CoroutineScope(SupervisorJob() + mainDispatcher)
            val ioScope = CoroutineScope(SupervisorJob() + ioDispatcher)
            try {
                val foreground = MutableStateFlow(true)
                val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, backgroundScope)
                val runtime =
                    AndroidGuidanceRuntime(
                        application = context,
                        directions = directions,
                        settings = FakeSettingsRepository(),
                        mainScope = mainScope,
                        ioScope = ioScope,
                        isAppForeground = foreground,
                    )
                val oldScreen: PermissionRequester = { /* disposed on recreate */ }
                runtime.bindPermissionRequester(restored = true, requester = oldScreen)
                runtime.start()
                runCurrent()

                var started = false
                runtime.prepareStart { started = true }
                foreground.value = false
                runtime.unbindPermissionRequester(oldScreen, preservePending = true)
                runCurrent()
                ioDispatcher.scheduler.advanceUntilIdle()
                runCurrent()

                // First recreated activity: started, then relaunched again before it composed.
                foreground.value = true
                runCurrent()
                foreground.value = false
                runCurrent()
                // Second recreated activity starts and binds within the window.
                foreground.value = true
                runCurrent()
                var askCalls = 0
                runtime.bindPermissionRequester(restored = true) { onResult ->
                    askCalls += 1
                    onResult()
                }
                runCurrent()

                assertEquals("The second recreated activity asks once", 1, askCalls)
                assertTrue("Start goes on after two quick recreations", started)
                // Nothing left over fires later.
                advanceTimeBy(AndroidGuidanceRuntime.RECREATION_HANDOFF_TIMEOUT_MS * 2)
                runCurrent()
                assertEquals(1, askCalls)
            } finally {
                mainScope.cancel()
                ioScope.cancel()
            }
        }

    @Test
    fun prepareStartClearsSpeechOwnedWhenStartGuidanceReturnsEarly() {
        shadowOf(context).grantPermissions(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.POST_NOTIFICATIONS,
        )
        val directions = DirectionsController(Routing { _, _ -> RouteAnswer.Unreachable }, testScope)
        val runtime =
            AndroidGuidanceRuntime(
                context,
                directions,
                FakeSettingsRepository(),
                testScope,
                testScope,
                isAppForeground = MutableStateFlow(true),
            )
        runtime.start()

        // No found route: startGuidance returns early without guiding.
        var ownedWhileStarting = false
        runtime.prepareStart {
            ownedWhileStarting = runtime.speechOwned.value
            directions.startGuidance(origin, 5.0)
        }
        assertTrue("The app is in the foreground: the service owns speech while Start runs", ownedWhileStarting)
        assertFalse("speechOwned must be cleared when startGuidance did not start guiding", runtime.speechOwned.value)
    }

    @Test
    fun firstStartAfterColdLaunchStartsTheServiceThoughTheRuntimeIsBuiltAfterTheActivityStarted() =
        runTest {
            shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            // As in PubkyMapsApplication.onCreate, whose first line builds the tracker before any
            // activity starts (the whole application does not start under Robolectric: its onCreate
            // starts the account, updater and downloads on other threads, see RegionDownloadsJobTest).
            val foreground = AppForeground(context)
            // The first activity is started (and resumed) before anything reads the runtime, as
            // MainActivity's first composition reads it only after onStart.
            val activity = Robolectric.buildActivity(Activity::class.java).setup()
            assertTrue(foreground.inForeground.value)

            var startCount = 0
            val routing = Routing { _, _ -> RouteAnswer.Found(sampleRoute(), "s") }
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = testDispatcher
            val directions = DirectionsController(routing, backgroundScope, work = testDispatcher)
            val runtime =
                AndroidGuidanceRuntime(
                    application = context,
                    directions = directions,
                    settings = FakeSettingsRepository(),
                    mainScope = backgroundScope,
                    ioScope = backgroundScope,
                    startService = {
                        startCount += 1
                        true
                    },
                    isAppForeground = foreground.inForeground,
                )
            runtime.start()
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            runtime.prepareStart { directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich") }
            runCurrent()
            assertEquals("Start on a cold-launched app must start the guidance service", 1, startCount)
            assertTrue(runtime.speechOwned.value)

            // Leaving the app takes it out of the foreground; coming back puts it in again.
            activity.pause().stop()
            assertFalse(foreground.inForeground.value)
            activity.start()
            assertTrue(foreground.inForeground.value)
            activity.stop().destroy()
        }

    @Test
    fun enterForegroundIllegalStateStopsServiceAndHandsGuidanceBackToScreen() =
        runTest(UnconfinedTestDispatcher()) {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val routing = Routing { _, _ -> RouteAnswer.Found(sampleRoute(), "s") }
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = testDispatcher
            val directions = DirectionsController(routing, backgroundScope, work = testDispatcher)
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")

            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = MutableStateFlow(true),
                )
            GuidanceService.testRuntime = runtime
            GuidanceService.startForegroundForTest = {
                throw IllegalStateException("ForegroundServiceStartNotAllowedException")
            }

            val controller =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            val service = controller.create().startCommand(0, 0).get()
            try {
                runCurrent()

                assertTrue("Service must stop itself when startForeground throws IllegalStateException", shadowOf(service).isStoppedBySelf)
                assertFalse("speechOwned must hand speech back to on-screen GuidanceRoute", runtime.speechOwned.value)
                assertFalse("locationActive must hand location back to on-screen GuidanceRoute", runtime.locationActive.value)
                assertTrue("Guidance itself remains active on screen", directions.directions.value?.guiding == true)
            } finally {
                controller.destroy()
            }

            // While runtime.start() is running in foreground, a blocked foreground start must not spin on 1 Hz fixes
            // until the app leaves and returns to the foreground.
            var restartAttempts = 0
            val foreground = MutableStateFlow(true)
            val retryRuntime =
                AndroidGuidanceRuntime(
                    application = context,
                    directions = directions,
                    settings = FakeSettingsRepository(),
                    mainScope = backgroundScope,
                    ioScope = backgroundScope,
                    startService = { ctx ->
                        restartAttempts += 1
                        val c =
                            Robolectric.buildService(
                                GuidanceService::class.java,
                                Intent(ctx, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                            )
                        c.create().startCommand(0, 0).get()
                        c.destroy()
                        true
                    },
                    isAppForeground = foreground,
                )
            GuidanceService.testRuntime = retryRuntime
            retryRuntime.start()
            runCurrent()
            assertEquals(1, restartAttempts)

            directions.guide(GeoPoint(origin.lat - 0.0001, origin.lon), 5.0, Instant.fromEpochMilliseconds(2_000L))
            runCurrent()
            assertEquals("Failed foreground start must not retry on subsequent GPS fixes", 1, restartAttempts)
            assertFalse(retryRuntime.speechOwned.value)

            // Leaving and returning to foreground clears the block and allows starting again.
            GuidanceService.startForegroundForTest = null
            foreground.value = false
            runCurrent()
            foreground.value = true
            runCurrent()
            assertEquals(2, restartAttempts)
        }

    @Test
    fun runtimeDoesNotStartServiceInBackgroundAndStartsWhenForegroundReturns() =
        runTest {
            shadowOf(context).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
            var startCount = 0
            val foreground = MutableStateFlow(false)
            val routing = Routing { _, _ -> RouteAnswer.Found(sampleRoute(), "s") }
            val testDispatcher = UnconfinedTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = testDispatcher
            val directions = DirectionsController(routing, backgroundScope, work = testDispatcher)
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")

            val runtime =
                AndroidGuidanceRuntime(
                    application = context,
                    directions = directions,
                    settings = FakeSettingsRepository(),
                    mainScope = backgroundScope,
                    ioScope = backgroundScope,
                    startService = {
                        startCount += 1
                        true
                    },
                    isAppForeground = foreground,
                )
            runtime.start()
            runCurrent()

            assertEquals("Must not call startForegroundService while app is backgrounded", 0, startCount)
            assertFalse(runtime.speechOwned.value)

            foreground.value = true
            runCurrent()
            assertEquals("Must start service once app returns to foreground", 1, startCount)
            assertTrue(runtime.speechOwned.value)
        }

    @Test
    fun arrivalStopTimeoutStillFiresWhenDirectionsEmitsEverySecond() =
        runTest {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val lm = context.getSystemService(LocationManager::class.java)
            shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            val routing = Routing { _, _ -> RouteAnswer.Found(sampleRoute(), "s") }
            val dispatcher = StandardTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = dispatcher
            val directions = DirectionsController(routing, backgroundScope, work = UnconfinedTestDispatcher(testScheduler))
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")

            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime

            val controller =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            val service = controller.create().startCommand(0, 0).get()
            try {
                runCurrent()

                // Leave TextToSpeech uninitialized (ready == null) and arrive, then simulate 1 Hz UI fixes.
                directions.guide(dest, 5.0, Instant.fromEpochMilliseconds(1_000L))
                runCurrent()
                assertTrue(directions.directions.value?.hasArrived == true)
                assertFalse("Must wait for speaker init deadline before stopping", shadowOf(service).isStoppedBySelf)

                repeat(5) { step ->
                    advanceTimeBy(500)
                    runCurrent()
                    if (step < 2) {
                        assertFalse("Must still wait before 1.5 s init deadline expires", shadowOf(service).isStoppedBySelf)
                    }
                    directions.guide(
                        GeoPoint(dest.lat + (step + 1) * 0.00001, dest.lon),
                        5.0,
                        Instant.fromEpochMilliseconds(2_000L + step * 500L),
                    )
                    runCurrent()
                }
                assertTrue(
                    "Arrival stop deadline must fire despite continuous guide() emissions",
                    shadowOf(service).isStoppedBySelf,
                )
            } finally {
                controller.destroy()
            }

            // Also verify the 8 s arrival speech timeout fires despite continuous 1 Hz fixes when TTS stalls mid-speech.
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")
            val speechController =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            val speechService = speechController.create().startCommand(0, 0).get()
            try {
                runCurrent()
                ShadowTextToSpeech.addLanguageAvailability(Locale.US)
                val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
                tts.onInitListener.onInit(TextToSpeech.SUCCESS)
                runCurrent()

                directions.guide(dest, 5.0, Instant.fromEpochMilliseconds(10_000L))
                runCurrent()
                assertTrue(directions.directions.value?.hasArrived == true)
                assertFalse("Must wait for arrival speech before stopping", shadowOf(speechService).isStoppedBySelf)

                // Simulate 1 Hz GPS jitter within 25 m for 9 s without TTS ever calling onDone().
                repeat(9) { step ->
                    advanceTimeBy(1_000)
                    runCurrent()
                    if (step < 7) {
                        assertFalse("Must still wait before 8 s speech deadline expires", shadowOf(speechService).isStoppedBySelf)
                    }
                    directions.guide(
                        GeoPoint(dest.lat + (step + 1) * 0.00001, dest.lon),
                        5.0,
                        Instant.fromEpochMilliseconds(11_000L + step * 1_000L),
                    )
                    runCurrent()
                }
                assertTrue(
                    "Arrival speech timeout must stop service even when GPS fixes arrive every second",
                    shadowOf(speechService).isStoppedBySelf,
                )
            } finally {
                speechController.destroy()
            }
        }

    @Test
    fun transitGuidanceTicksInBackgroundAndStopsServiceOnTimetableArrival() =
        runTest {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            var now = Instant.parse("2026-12-30T10:10:00Z")
            val fakeClock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val startTime = Instant.parse("2026-12-30T10:05:00Z")
            val endTime = Instant.parse("2026-12-30T10:11:00Z")
            val leg =
                TransitLeg(
                    mode = TransitLegMode.Tram,
                    routeShortName = "4",
                    routeLongName = "Tram 4",
                    routeColorHex = null,
                    routeTextColorHex = null,
                    headsign = "Kunsthaus",
                    agencyName = "VBZ",
                    from = TransitStopPoint("Central", origin, time = startTime, timeZoneId = "UTC"),
                    to = TransitStopPoint("Kunsthaus", dest, arrivalTime = endTime, timeZoneId = "UTC"),
                    durationSeconds = 360L,
                    distanceMeters = 1400.0,
                    points = listOf(origin, dest),
                    intermediateStops = emptyList(),
                    realTime = true,
                    cancelled = false,
                )
            val trip =
                TransitItinerary(
                    id = "trip-bg-1",
                    startTime = startTime,
                    endTime = endTime,
                    durationSeconds = 360L,
                    transfers = 0,
                    legs = listOf(leg),
                )
            val transit =
                TransitRouting { _, _, _, _ ->
                    TransitPlanAnswer.Found(TransitPlan(itineraries = listOf(trip), server = "https://t.test"))
                }
            val directions =
                DirectionsController(
                    routing = Routing { _, _ -> RouteAnswer.Unreachable },
                    scope = backgroundScope,
                    transit = transit,
                    clock = fakeClock,
                )
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Transit)
            runCurrent()
            directions.startGuidance(null, placeName = "Kunsthaus Zurich")
            runCurrent()
            assertFalse(directions.directions.value?.hasArrived ?: true)

            val dispatcher = StandardTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = dispatcher
            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(AppSettings(voiceGuidance = false)),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime

            val controller =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            val service = controller.create().startCommand(0, 0).get()
            try {
                runCurrent()
                assertFalse(shadowOf(service).isStoppedBySelf)

                // Advance timetable past arrival with screen off (no UI tickTransit running).
                now = endTime + 1.minutes
                advanceTimeBy(15_000L)
                runCurrent()

                assertTrue("Background ticker must call tickTransit() and reach arrival", directions.directions.value?.hasArrived == true)
                assertTrue("Service must stop itself once transit arrives", shadowOf(service).isStoppedBySelf)
            } finally {
                controller.destroy()
            }
        }

    @SuppressLint("MissingPermission")
    @Test
    fun coarseLocationFallsBackToNextProviderWhenFirstThrows() {
        val lm = context.getSystemService(LocationManager::class.java)
        val shadowLm = shadowOf(lm)
        shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)
        shadowLm.setProviderEnabled(LocationManager.FUSED_PROVIDER, true)
        shadowOf(context).grantPermissions(Manifest.permission.ACCESS_COARSE_LOCATION)

        val attempted = mutableListOf<String>()
        val monitor =
            GuidanceLocationMonitor(
                context = context,
                requestUpdates = { manager, provider, minTimeMs, minDistanceM, listener ->
                    attempted += provider
                    if (provider == LocationManager.NETWORK_PROVIDER) {
                        throw SecurityException("network provider refused")
                    }
                    manager.requestLocationUpdates(provider, minTimeMs, minDistanceM, listener, Looper.getMainLooper())
                },
            ) { _, _, _, _ -> true }

        assertTrue("Must fall back to next candidate when first throws", monitor.start())
        assertEquals(listOf(LocationManager.NETWORK_PROVIDER, LocationManager.FUSED_PROVIDER), attempted)
        monitor.stop()
    }

    @Test
    fun recreatedActivityStillHandlesOpenGuidanceNotificationIntent() {
        val guidanceIntent = Intent(context, MainActivity::class.java).setAction(GuidanceService.ACTION_OPEN_GUIDANCE)
        var reopened = 0
        var otherHandled = 0
        handleCreateIntent(
            intent = guidanceIntent,
            hasSavedState = true,
            onGuidanceOpen = { reopened += 1 },
            onOtherIntent = { otherHandled += 1 },
        )
        assertEquals(1, reopened)
        assertEquals(0, otherHandled)
        assertNull("Handled guidance action is cleared so later rotations stay on current screen", guidanceIntent.action)

        // Regular map links are still skipped when recreated from savedState.
        val viewIntent = Intent(Intent.ACTION_VIEW)
        handleCreateIntent(
            intent = viewIntent,
            hasSavedState = true,
            onGuidanceOpen = { reopened += 1 },
            onOtherIntent = { otherHandled += 1 },
        )
        assertEquals(1, reopened)
        assertEquals(0, otherHandled)
    }

    @Test
    fun uiEndGuidanceWithActiveRuntimeStopsServiceAndRemovesNotification() =
        runTest {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val lm = context.getSystemService(LocationManager::class.java)
            shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            val routing = Routing { _, _ -> RouteAnswer.Found(sampleRoute(), "s") }
            GuidanceService.serviceDispatcher = StandardTestDispatcher(testScheduler)
            val directions = DirectionsController(routing, backgroundScope, work = UnconfinedTestDispatcher(testScheduler))

            var serviceController: org.robolectric.android.controller.ServiceController<GuidanceService>? = null
            val runtime =
                AndroidGuidanceRuntime(
                    application = context,
                    directions = directions,
                    settings = FakeSettingsRepository(),
                    mainScope = backgroundScope,
                    ioScope = backgroundScope,
                    startService = { ctx ->
                        val c =
                            Robolectric.buildService(
                                GuidanceService::class.java,
                                Intent(ctx, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                            )
                        serviceController = c
                        c.create().startCommand(0, 0)
                        true
                    },
                    isAppForeground = MutableStateFlow(true),
                )
            GuidanceService.testRuntime = runtime
            runtime.start()

            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")
            runCurrent()

            val controller = serviceController
            assertNotNull(controller)
            val service = controller!!.get()
            try {
                val nm = context.getSystemService(NotificationManager::class.java)
                assertTrue(nm.activeNotifications.any { it.id == GuidanceService.NOTIFICATION_ID })

                // Ending from UI (End button / System Back) triggers runtime.start() before GuidanceService.runJob.
                directions.endGuidance()
                runCurrent()

                assertTrue("Service must stop itself when UI ends guidance", shadowOf(service).isStoppedBySelf)
                assertTrue("Foreground state must be removed on UI End", shadowOf(service).isForegroundStopped)
                assertFalse(
                    "Ongoing notification must be cancelled on UI End",
                    nm.activeNotifications.any { it.id == GuidanceService.NOTIFICATION_ID },
                )
            } finally {
                controller.destroy()
            }
        }

    @Test
    fun screenOffGuidanceServiceEstimatesThroughTunnelAndSpeaksFork() =
        runTest {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val lm = context.getSystemService(LocationManager::class.java)
            shadowOf(lm).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            val tunnelPoints = List(21) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) }
            val legMeters = 1000.0
            val forkPoint = tunnelPoints[10]
            val endPoint = tunnelPoints.last()
            val tunnelRoute =
                Route(
                    seconds = 100.0,
                    meters = 2000.0,
                    points = tunnelPoints,
                    steps =
                        listOf(
                            RouteStep(
                                instruction = "Drive north.",
                                turn = Turn.Depart,
                                meters = legMeters,
                                at = tunnelPoints.first(),
                                shapeIndex = 0,
                                seconds = 50.0,
                            ),
                            RouteStep(
                                instruction = "Keep left at the fork onto A2.",
                                turn = Turn.KeepLeft,
                                meters = legMeters,
                                at = forkPoint,
                                shapeIndex = 10,
                                seconds = 50.0,
                            ),
                            RouteStep(
                                instruction = "Arrive at Destination.",
                                turn = Turn.Arrive,
                                meters = 0.0,
                                at = endPoint,
                                shapeIndex = 20,
                                seconds = 0.0,
                            ),
                        ),
                )
            val traceJson =
                """{"units":"kilometers","edges":[{"tunnel":true,"toll":false,"length":2.0,"speed":72.0,"begin_shape_index":0,"end_shape_index":20}]}"""
            val routing =
                object : Routing, to.pubky.maps.routing.TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(tunnelRoute, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }

            val dispatcher = StandardTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = dispatcher
            val directions = DirectionsController(routing, backgroundScope, work = dispatcher, timeSource = testScheduler.timeSource)
            directions.start("osm:node/1", endPoint, tunnelPoints.first(), mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(tunnelPoints.first(), 5.0, placeName = "Gotthard")
            advanceTimeBy(10_000)
            directions.guide(tunnelPoints[2], 5.0)
            runCurrent()

            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(AppSettings(voiceGuidance = true)),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime

            val controller =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            val service = controller.create().startCommand(0, 0).get()
            try {
                runCurrent()
                ShadowTextToSpeech.addLanguageAvailability(Locale.US)
                val tts = shadowOf(ShadowTextToSpeech.getLastTextToSpeechInstance())
                tts.onInitListener.onInit(TextToSpeech.SUCCESS)
                runCurrent()
                val spokenBeforeLoss = tts.spokenTextList.size

                // Advance virtual clock while screen is off and no GPS fixes arrive:
                // GuidanceService's 1 s ticker drives progress through the tunnel and speaks the fork!
                repeat(42) {
                    advanceTimeBy(1_000)
                    runCurrent()
                }

                val state = directions.directions.value!!
                assertTrue("Expected tunnel estimation while screen off", state.tunnelEstimated)
                assertTrue(
                    "Expected progress past 900 m without GPS (was ${state.progress?.along})",
                    (state.progress?.along ?: 0.0) > 900.0,
                )
                val newSpoken = tts.spokenTextList.drop(spokenBeforeLoss)
                assertTrue(
                    "Expected fork announcement spoken inside tunnel (got $newSpoken)",
                    newSpoken.any { it.contains("Keep left at the fork onto A2.") },
                )
                val nm = context.getSystemService(NotificationManager::class.java)
                assertTrue(nm.activeNotifications.any { it.id == GuidanceService.NOTIFICATION_ID })

                service.onStartCommand(Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_END), 0, 1)
                runCurrent()
                assertTrue(shadowOf(service).isStoppedBySelf)
            } finally {
                controller.destroy()
            }
        }

    @Suppress("DEPRECATION") // Robolectric ShadowLocationManager exposes registered listeners via a deprecated property.
    @Test
    fun locationSwitchedOffOrPermissionRevokedInTunnelStopsEstimationAndRestoresRealPosition() =
        runTest {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val lm = context.getSystemService(LocationManager::class.java)
            val shadowLm = shadowOf(lm)
            shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            val tunnelPoints = List(21) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) }
            val endPoint = tunnelPoints.last()
            val tunnelRoute =
                Route(
                    seconds = 100.0,
                    meters = 2000.0,
                    points = tunnelPoints,
                    steps =
                        listOf(
                            RouteStep("Drive north.", Turn.Depart, 2000.0, tunnelPoints.first(), shapeIndex = 0, seconds = 100.0),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, endPoint, shapeIndex = 20, seconds = 0.0),
                        ),
                )
            val traceJson =
                """{"units":"kilometers","edges":[{"tunnel":true,"toll":false,"length":2.0,"speed":72.0,"begin_shape_index":0,"end_shape_index":20}]}"""
            val routing =
                object : Routing, to.pubky.maps.routing.TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(tunnelRoute, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }

            val dispatcher = StandardTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = dispatcher
            val directions = DirectionsController(routing, backgroundScope, work = dispatcher, timeSource = testScheduler.timeSource)
            directions.start("osm:node/1", endPoint, tunnelPoints.first(), mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(tunnelPoints.first(), 5.0, placeName = "Gotthard")
            advanceTimeBy(10_000)
            val lastRealPos = tunnelPoints[2]
            directions.guide(lastRealPos, 5.0)
            runCurrent()

            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(AppSettings(voiceGuidance = true)),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime

            val controller =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            controller.create().startCommand(0, 0).get()
            try {
                runCurrent()
                repeat(10) {
                    advanceTimeBy(1_000)
                    runCurrent()
                }
                val estimated = directions.directions.value!!
                assertTrue("Expected tunnel estimation before location loss", estimated.tunnelEstimated)
                assertTrue(estimated.positionEstimated)
                assertTrue((estimated.progress?.along ?: 0.0) > 300.0)

                // User turns off Location while driving in tunnel.
                shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
                shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
                shadowLm.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)
                for (listener in shadowLm.locationUpdateListeners) {
                    listener.onProviderDisabled(LocationManager.GPS_PROVIDER)
                }
                runCurrent()

                val stopped = directions.directions.value!!
                assertFalse("Estimation must stop when location is turned off", stopped.positionEstimated)
                assertFalse(stopped.tunnelEstimated)
                assertEquals(lastRealPos, stopped.position)

                // Further ticker cycles with location off must not resume advancing.
                repeat(5) {
                    advanceTimeBy(1_000)
                    runCurrent()
                }
                assertFalse(directions.directions.value!!.positionEstimated)
                assertEquals(lastRealPos, directions.directions.value!!.position)

                // Re-enable provider, receive a real fix, re-enter estimation, then revoke location permission.
                shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
                for (listener in shadowLm.locationUpdateListeners) {
                    listener.onProviderEnabled(LocationManager.GPS_PROVIDER)
                }
                advanceTimeBy(5_000)
                val secondRealPos = tunnelPoints[4]
                directions.guide(secondRealPos, 5.0)
                runCurrent()
                repeat(5) {
                    advanceTimeBy(1_000)
                    runCurrent()
                }
                assertTrue(directions.directions.value!!.tunnelEstimated)

                shadowOf(context).denyPermissions(
                    Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION,
                )
                repeat(3) {
                    advanceTimeBy(1_000)
                    runCurrent()
                }
                val afterRevoke = directions.directions.value!!
                assertFalse("Estimation must stop when location permission is revoked", afterRevoke.positionEstimated)
                assertFalse(afterRevoke.tunnelEstimated)
                assertEquals(secondRealPos, afterRevoke.position)
            } finally {
                controller.destroy()
            }
        }

    @Test
    fun clockSetBackAndNetworkAheadByThirtySecondsKeepAcceptingGpsFixesByElapsedRealtime() =
        runTest {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.ACCESS_COARSE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val lm = context.getSystemService(LocationManager::class.java)
            val shadowLm = shadowOf(lm)
            shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)

            val points = List(21) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) }
            val route =
                Route(
                    seconds = 100.0,
                    meters = 2000.0,
                    points = points,
                    steps =
                        listOf(
                            RouteStep("Drive north.", Turn.Depart, 2000.0, points.first(), shapeIndex = 0, seconds = 100.0),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, points.last(), shapeIndex = 20, seconds = 0.0),
                        ),
                )
            val routing = Routing { _, _ -> RouteAnswer.Found(route, "https://v.test") }
            val dispatcher = UnconfinedTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = dispatcher
            val directions = DirectionsController(routing, backgroundScope, work = dispatcher, timeSource = testScheduler.timeSource)
            directions.start("osm:node/1", points.last(), points.first(), mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(points.first(), 5.0, placeName = "Gotthard")

            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime
            val controller =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            controller.create().startCommand(0, 0).get()
            try {
                runCurrent()
                // 1. Network position with clock 30 s ahead of GPS.
                shadowLm.simulateLocation(
                    Location(LocationManager.NETWORK_PROVIDER).apply {
                        latitude = points[2].lat
                        longitude = points[2].lon
                        accuracy = 20f
                        time = 10_030_000L
                        elapsedRealtimeNanos = 10_000_000_000L
                    },
                )
                shadowOf(Looper.getMainLooper()).idle()
                runCurrent()
                assertEquals(points[2], directions.directions.value?.realPosition)

                // 2. GPS position arrives 2 s later with real UTC clock (28 s behind network time).
                shadowLm.simulateLocation(
                    Location(LocationManager.GPS_PROVIDER).apply {
                        latitude = points[4].lat
                        longitude = points[4].lon
                        accuracy = 5f
                        time = 10_002_000L
                        elapsedRealtimeNanos = 12_000_000_000L
                    },
                )
                shadowOf(Looper.getMainLooper()).idle()
                runCurrent()
                assertEquals(
                    "GPS fix must not be blocked by 30 s ahead network clock",
                    points[4],
                    directions.directions.value?.realPosition,
                )

                // 3. Phone clock set back 1 hour while driving; GPS elapsedRealtimeNanos keeps advancing.
                shadowLm.simulateLocation(
                    Location(LocationManager.GPS_PROVIDER).apply {
                        latitude = points[6].lat
                        longitude = points[6].lon
                        accuracy = 5f
                        time = 6_404_000L
                        elapsedRealtimeNanos = 14_000_000_000L
                    },
                )
                shadowOf(Looper.getMainLooper()).idle()
                runCurrent()
                assertEquals(
                    "GPS fix must still be accepted after 1 hour wall-clock rollback",
                    points[6],
                    directions.directions.value?.realPosition,
                )
            } finally {
                controller.destroy()
            }
        }

    @Test
    fun cachedPreTunnelFixIsIgnoredByElapsedRealtimeAndDroppedGpsDoesNotSuppressFallback() =
        runTest {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val lm = context.getSystemService(LocationManager::class.java)
            val shadowLm = shadowOf(lm)
            shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, true)

            val points = List(21) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) }
            val route =
                Route(
                    seconds = 100.0,
                    meters = 2000.0,
                    points = points,
                    steps =
                        listOf(
                            RouteStep("Drive north.", Turn.Depart, 2000.0, points.first(), shapeIndex = 0, seconds = 100.0),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, points.last(), shapeIndex = 20, seconds = 0.0),
                        ),
                )
            val traceJson =
                """{"units":"kilometers","edges":[{"tunnel":true,"toll":false,"length":2.0,"speed":72.0,"begin_shape_index":0,"end_shape_index":20}]}"""
            val routing =
                object : Routing, to.pubky.maps.routing.TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }
            val dispatcher = StandardTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = dispatcher
            val directions = DirectionsController(routing, backgroundScope, work = dispatcher, timeSource = testScheduler.timeSource)
            directions.start("osm:node/1", points.last(), points.first(), mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(points.first(), 5.0, placeName = "Gotthard")

            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime
            val controller =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            controller.create().startCommand(0, 0).get()
            try {
                runCurrent()
                ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(70))
                // Initial real GPS fix inside tunnel at elapsed 70 s.
                advanceTimeBy(10_000)
                shadowLm.simulateLocation(
                    Location(LocationManager.GPS_PROVIDER).apply {
                        latitude = points[2].lat
                        longitude = points[2].lon
                        accuracy = 5f
                        time = 20_000_000L
                        elapsedRealtimeNanos = android.os.SystemClock.elapsedRealtimeNanos()
                    },
                )
                shadowOf(Looper.getMainLooper()).idle()
                runCurrent()
                assertEquals(points[2], directions.directions.value?.realPosition)

                // Enter tunnel dead-reckoning for 5 s.
                repeat(5) {
                    ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(1))
                    advanceTimeBy(1_000)
                    runCurrent()
                }
                assertTrue(directions.directions.value!!.tunnelEstimated)
                val estAlong =
                    directions.directions.value!!
                        .progress!!
                        .along

                // Cached 65 s old GPS fix from before tunnel (elapsed 10 s vs now 75 s), even with a newer wall clock.
                shadowLm.simulateLocation(
                    Location(LocationManager.GPS_PROVIDER).apply {
                        latitude = points[0].lat
                        longitude = points[0].lon
                        accuracy = 5f
                        time = 30_000_000L
                        elapsedRealtimeNanos = 10_000_000_000L
                    },
                )
                shadowOf(Looper.getMainLooper()).idle()
                runCurrent()
                assertTrue("Cached pre-tunnel fix must not interrupt tunnel estimation", directions.directions.value!!.tunnelEstimated)
                assertEquals(points[2], directions.directions.value?.realPosition)
                assertEquals(
                    estAlong,
                    directions.directions.value!!
                        .progress!!
                        .along,
                    0.01,
                )

                // Future elapsedRealtimeNanos (> now) clamps to age 0, and subsequent normal fixes are accepted too.
                controller.destroy()
                val monitorResults = mutableListOf<Pair<kotlin.time.Duration, Boolean>>()
                var fakeNowNanos = 75_000_000_000L
                var networkListener: LocationListener? = null
                val ageMonitor =
                    GuidanceLocationMonitor(
                        context = context,
                        requestUpdates = { manager, provider, minTimeMs, minDistanceM, listener ->
                            if (provider == LocationManager.NETWORK_PROVIDER) networkListener = listener
                            @Suppress("MissingPermission")
                            manager.requestLocationUpdates(provider, minTimeMs, minDistanceM, listener, Looper.getMainLooper())
                        },
                        nowElapsedNanos = { fakeNowNanos },
                    ) { pt, acc, measuredAt, age ->
                        val accepted = directions.guide(pt, acc, measuredAt, age)
                        monitorResults += age to accepted
                        accepted
                    }
                assertTrue(ageMonitor.start())
                try {
                    shadowLm.simulateLocation(
                        Location(LocationManager.GPS_PROVIDER).apply {
                            latitude = points[3].lat
                            longitude = points[3].lon
                            accuracy = 5f
                            time = 32_000_000L
                            elapsedRealtimeNanos = 135_000_000_000L
                        },
                    )
                    shadowOf(Looper.getMainLooper()).idle()
                    runCurrent()
                    assertEquals(points[3], directions.directions.value?.realPosition)
                    ShadowSystemClock.advanceBy(java.time.Duration.ofSeconds(11))
                    fakeNowNanos = 86_000_000_000L
                    shadowLm.simulateLocation(
                        Location(LocationManager.NETWORK_PROVIDER).apply {
                            latitude = points[4].lat
                            longitude = points[4].lon
                            accuracy = 20f
                            time = 43_000_000L
                            elapsedRealtimeNanos = 86_000_000_000L
                        },
                    )
                    shadowOf(Looper.getMainLooper()).idle()
                    runCurrent()
                    assertEquals(points[4], directions.directions.value?.realPosition)
                    // Absent boot time (elapsedRealtimeNanos = 0) gets age 0; exact duplicate (point, time) is ignored.
                    val acceptedBeforeDup = directions.directions.value?.realPosition
                    networkListener!!.onLocationChanged(
                        Location(LocationManager.NETWORK_PROVIDER).apply {
                            latitude = points[4].lat
                            longitude = points[4].lon
                            accuracy = 20f
                            time = 43_000_000L
                            elapsedRealtimeNanos = 0L
                        },
                    )
                    runCurrent()
                    assertEquals(acceptedBeforeDup, directions.directions.value?.realPosition)
                    assertEquals(
                        listOf(
                            kotlin.time.Duration.ZERO to true,
                            kotlin.time.Duration.ZERO to true,
                            kotlin.time.Duration.ZERO to false,
                        ),
                        monitorResults,
                    )
                } finally {
                    ageMonitor.stop()
                }

                // Dropped GPS fixes (invalid coordinates or rejected by onFix) must not mark GPS alive and suppress fallback.
                val forwarded = mutableListOf<GeoPoint>()
                var rejectNextGps = false
                val monitor =
                    GuidanceLocationMonitor(context) { pt, _, _, _ ->
                        if (rejectNextGps) {
                            rejectNextGps = false
                            false
                        } else {
                            forwarded += pt
                            true
                        }
                    }
                assertTrue(monitor.start())
                shadowLm.simulateLocation(
                    Location(LocationManager.GPS_PROVIDER).apply {
                        latitude = Double.NaN
                        longitude = 8.5
                        accuracy = 5f
                        time = 40_000_000L
                        elapsedRealtimeNanos = 25_000_000_000L
                    },
                )
                rejectNextGps = true
                shadowLm.simulateLocation(
                    Location(LocationManager.GPS_PROVIDER).apply {
                        latitude = points[2].lat
                        longitude = points[2].lon
                        accuracy = 500f
                        time = 42_000_000L
                        elapsedRealtimeNanos = 27_000_000_000L
                    },
                )
                shadowOf(Looper.getMainLooper()).idle()
                assertFalse("GPS fix must reach onFix so rejection is exercised", rejectNextGps)
                shadowLm.simulateLocation(
                    Location(LocationManager.NETWORK_PROVIDER).apply {
                        latitude = points[3].lat
                        longitude = points[3].lon
                        accuracy = 20f
                        time = 44_000_000L
                        elapsedRealtimeNanos = 29_000_000_000L
                    },
                )
                shadowOf(Looper.getMainLooper()).idle()
                assertEquals(
                    "Invalid/dropped GPS fix must not suppress fallback NETWORK_PROVIDER",
                    listOf(points[3]),
                    forwarded,
                )
                monitor.stop()
            } finally {
                controller.destroy()
            }
        }

    @Suppress("DEPRECATION") // Robolectric ShadowLocationManager exposes registered listeners via a deprecated property.
    @Test
    fun locationOffAndOnResumesServiceGuidanceAndServiceWithoutMonitorStopsEstimationWhenLocationOff() =
        runTest {
            shadowOf(context).grantPermissions(
                Manifest.permission.ACCESS_FINE_LOCATION,
                Manifest.permission.POST_NOTIFICATIONS,
            )
            val lm = context.getSystemService(LocationManager::class.java)
            val shadowLm = shadowOf(lm)
            shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
            val points = List(21) { i -> GeoPoint(47.0 + i * 0.0009, 8.5) }
            val route =
                Route(
                    seconds = 100.0,
                    meters = 2000.0,
                    points = points,
                    steps =
                        listOf(
                            RouteStep("Drive north.", Turn.Depart, 2000.0, points.first(), shapeIndex = 0, seconds = 100.0),
                            RouteStep("Arrive.", Turn.Arrive, 0.0, points.last(), shapeIndex = 20, seconds = 0.0),
                        ),
                )
            val traceJson =
                """{"units":"kilometers","edges":[{"tunnel":true,"toll":false,"length":2.0,"speed":72.0,"begin_shape_index":0,"end_shape_index":20}]}"""
            val routing =
                object : Routing, to.pubky.maps.routing.TollTraceRouting {
                    override suspend fun route(
                        points: List<GeoPoint>,
                        mode: TravelMode,
                    ): RouteAnswer = RouteAnswer.Found(route, "https://v.test")

                    override suspend fun traceAttributes(
                        server: String,
                        encodedPolyline: String,
                    ): String = traceJson
                }

            val dispatcher = StandardTestDispatcher(testScheduler)
            GuidanceService.serviceDispatcher = dispatcher
            val directions = DirectionsController(routing, backgroundScope, work = dispatcher, timeSource = testScheduler.timeSource)
            directions.start("osm:node/1", points.last(), points.first(), mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(points.first(), 5.0, placeName = "Gotthard")
            advanceTimeBy(10_000)
            directions.guide(points[2], 5.0)
            runCurrent()

            val runtime =
                AndroidGuidanceRuntime(
                    context,
                    directions,
                    FakeSettingsRepository(),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime
            val controller =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            controller.create().startCommand(0, 0).get()
            try {
                runCurrent()
                repeat(5) {
                    advanceTimeBy(1_000)
                    runCurrent()
                }
                assertTrue(directions.directions.value!!.tunnelEstimated)

                // Turn location off, then back on, and send a real fix -> tunnel estimation resumes.
                shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
                shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
                shadowLm.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)
                for (listener in shadowLm.locationUpdateListeners) {
                    listener.onProviderDisabled(LocationManager.GPS_PROVIDER)
                }
                runCurrent()
                assertFalse(directions.directions.value!!.positionEstimated)

                shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, true)
                for (listener in shadowLm.locationUpdateListeners) {
                    listener.onProviderEnabled(LocationManager.GPS_PROVIDER)
                }
                advanceTimeBy(5_000)
                shadowLm.simulateLocation(
                    Location(LocationManager.GPS_PROVIDER).apply {
                        latitude = points[4].lat
                        longitude = points[4].lon
                        accuracy = 5f
                        time = 25_000_000L
                        elapsedRealtimeNanos = 25_000_000_000L
                    },
                )
                shadowOf(Looper.getMainLooper()).idle()
                runCurrent()
                repeat(5) {
                    advanceTimeBy(1_000)
                    runCurrent()
                }
                assertTrue("Tunnel estimation must resume after location returns", directions.directions.value!!.tunnelEstimated)
                assertEquals(points[4], directions.directions.value!!.realPosition)
            } finally {
                controller.destroy()
            }

            // Now test service WITHOUT a monitor (requestLocationUpdates refuses -> locationMonitor == null) while permission is still held:
            // tickerJob must NOT treat permission alone as location-on and call tickGuidance().
            shadowLm.setProviderEnabled(LocationManager.GPS_PROVIDER, false)
            shadowLm.setProviderEnabled(LocationManager.NETWORK_PROVIDER, false)
            shadowLm.setProviderEnabled(LocationManager.FUSED_PROVIDER, false)
            shadowLm.setLocationEnabled(false)
            GuidanceService.requestLocationUpdatesForTest = { _, _, _, _, _ ->
                throw SecurityException("simulated monitor refusal")
            }
            val directions2 = DirectionsController(routing, backgroundScope, work = dispatcher, timeSource = testScheduler.timeSource)
            directions2.start("osm:node/1", points.last(), points.first(), mode = TravelMode.Car)
            runCurrent()
            directions2.startGuidance(points.first(), 5.0, placeName = "Gotthard")
            advanceTimeBy(10_000)
            directions2.guide(points[2], 5.0)
            runCurrent()
            val runtime2 =
                AndroidGuidanceRuntime(
                    context,
                    directions2,
                    FakeSettingsRepository(),
                    backgroundScope,
                    backgroundScope,
                    isAppForeground = background,
                )
            GuidanceService.testRuntime = runtime2
            val controller2 =
                Robolectric.buildService(
                    GuidanceService::class.java,
                    Intent(context, GuidanceService::class.java).setAction(GuidanceService.ACTION_START),
                )
            controller2.create().startCommand(0, 0).get()
            try {
                runCurrent()
                assertFalse("Monitor must not be active when all providers fail/disabled", runtime2.locationActive.value)
                repeat(5) {
                    advanceTimeBy(1_000)
                    runCurrent()
                }
                assertFalse(
                    "Service without monitor must not tick estimation when location is off even with permission granted",
                    directions2.directions.value!!.tunnelEstimated,
                )
                assertFalse(directions2.directions.value!!.positionEstimated)
            } finally {
                controller2.destroy()
            }
        }
}
