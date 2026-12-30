package to.pubky.maps.android

import android.Manifest
import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.ServiceInfo
import android.location.Location
import android.location.LocationManager
import android.os.Looper
import android.speech.tts.TextToSpeech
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
import kotlinx.coroutines.test.UnconfinedTestDispatcher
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
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.routing.hasArrived
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory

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
        assertEquals(Notification.VISIBILITY_PUBLIC, notification.visibility)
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
        val runtime = AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope)
        var askCalls = 0
        runtime.bindPermissionRequester { onResult ->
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
        val runtime = AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope)
        var pendingComplete: (() -> Unit)? = null
        var askCalls = 0
        runtime.bindPermissionRequester { complete ->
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
            val directions = DirectionsController(routing, backgroundScope)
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
        val monitor = GuidanceLocationMonitor(context) { pt, _, _ -> fixes += pt }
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
        val runtime = AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), testScope, testScope)
        var askCalls = 0
        runtime.bindPermissionRequester { onResult ->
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
        val coarseMonitor = GuidanceLocationMonitor(context) { pt, _, _ -> fixes += pt }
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
        val fineMonitor = GuidanceLocationMonitor(context) { pt, _, _ -> fixes += pt }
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
            val directions = DirectionsController(routing, backgroundScope)
            directions.start("osm:node/1", dest, origin, mode = TravelMode.Car)
            runCurrent()
            directions.startGuidance(origin, 5.0, placeName = "Kunsthaus Zurich")

            val runtime = AndroidGuidanceRuntime(context, directions, FakeSettingsRepository(), backgroundScope, backgroundScope)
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
}
