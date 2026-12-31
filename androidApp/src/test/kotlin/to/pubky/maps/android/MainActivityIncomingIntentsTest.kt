package to.pubky.maps.android

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.Looper
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createEmptyComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import to.pubky.maps.AppInfo
import to.pubky.maps.AppMapScreenUi
import to.pubky.maps.AppNavigation
import to.pubky.maps.IncomingActivityIntent
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.SettingsRepository
import to.pubky.maps.links.AppLinks
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.InstalledApps
import to.pubky.maps.links.LinkFormat
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.map.CardLaidOut
import to.pubky.maps.map.TrackFitEffect
import to.pubky.maps.tracks.AppTracks
import to.pubky.maps.tracks.TrackFile
import to.pubky.maps.tracks.TrackFiles
import to.pubky.maps.tracks.TrackReader
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.links.TravelMode as LinkTravelMode

/**
 * Verifies that incoming map links, GPX tracks, and guidance notification taps delivered to
 * [MainActivity] right before or during configuration-change recreation survive into the recreated
 * activity and navigate back to the map screen.
 */
@OptIn(ExperimentalCoroutinesApi::class, ExperimentalTestApi::class)
@RunWith(RobolectricTestRunner::class)
@Config(application = Application::class, qualifiers = "w412dp-h915dp-notnight-mdpi")
class MainActivityIncomingIntentsTest {
    @get:Rule
    val compose = createEmptyComposeRule()

    private val context: Application = ApplicationProvider.getApplicationContext()
    private val openedLinkTexts = mutableListOf<String>()
    private var activeScope: CoroutineScope? = null

    private val gpx =
        """
        <gpx version="1.1">
          <trk><name>Uetliberg</name><trkseg>
            <trkpt lat="47.3779" lon="8.5403"/>
            <trkpt lat="47.3497" lon="8.4914"/>
          </trkseg></trk>
        </gpx>
        """.trimIndent()

    @After
    fun tearDown() {
        MainActivity.testHost = null
        openedLinkTexts.clear()
        activeScope?.cancel()
        activeScope = null
    }

    private class FakeSettingsRepository(
        initialSettings: AppSettings? = AppSettings(),
    ) : SettingsRepository {
        private val state = MutableStateFlow(initialSettings)
        override val settings: StateFlow<AppSettings?> = state
        override val stored = MutableStateFlow(initialSettings ?: AppSettings())
        override val storedState: StateFlow<AppSettings?> = stored

        fun finishLoad(loaded: AppSettings = AppSettings()) {
            stored.value = loaded
            state.value = loaded
        }

        override fun update(transform: (AppSettings) -> AppSettings) =
            kotlinx.coroutines.Job().apply { complete() }.also {
                val next = transform(stored.value)
                stored.value = next
                state.value = next
            }
    }

    private inner class TestHost(
        initialSettings: AppSettings? = AppSettings(),
    ) : MainActivityHost {
        override val pendingActivityIntents = PendingActivityIntents()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate).also { activeScope = it }
        val settings = FakeSettingsRepository(initialSettings)
        val mapLinks =
            object : MapLinks {
                override fun read(text: String): OpenedLink {
                    openedLinkTexts += text
                    return OpenedLink(
                        sourceUri = text,
                        provider = LinkProvider.Geo,
                        name = "Pin",
                        point = GeoPoint(47.3769, 8.5417),
                        pointIsView = false,
                        osm = null,
                        zoom = null,
                        query = null,
                        fromPinakes = false,
                    )
                }

                override suspend fun open(
                    text: String,
                    pinakesServers: List<String>,
                ): OpenedLink =
                    OpenedLink(
                        sourceUri = text,
                        provider = LinkProvider.Geo,
                        name = "Pin",
                        point = GeoPoint(47.3769, 8.5417),
                        pointIsView = false,
                        osm = null,
                        zoom = null,
                        query = null,
                        fromPinakes = false,
                    )

                override fun placeLink(
                    format: LinkFormat,
                    place: LinkTarget,
                ): String? = null

                override fun directionsLink(
                    format: LinkFormat,
                    place: LinkTarget,
                    mode: LinkTravelMode,
                ): String? = null
            }
        val linkedPlaces = LinkedPlaces(mapLinks, scope)

        // Reads the GPX on the test's main thread: idleMain() waits for it, as it cannot wait for Dispatchers.Default.
        val trackFiles = TrackFiles(TrackReader { TrackFile.Read("hike.gpx", gpx) }, scope, parsing = Dispatchers.Main.immediate)
        val fittedTrackOpenings = mutableListOf<Long>()
        var latestUi: AppMapScreenUi? = null
        var onMapDestination = false

        @Composable
        override fun Content(
            appInfo: AppInfo,
            incomingIntents: Flow<IncomingActivityIntent>,
            onMapDrawn: () -> Unit,
            onDarkChange: (Boolean) -> Unit,
        ) {
            val links =
                remember {
                    AppLinks(
                        mapLinks = mapLinks,
                        linkedPlaces = linkedPlaces,
                        share = {},
                        installedApps =
                            object : InstalledApps {
                                override fun isInstalled(packageName: String) = false

                                override fun canOpenGeo() = false
                            },
                        openApp = {},
                    )
                }
            val tracks = remember { AppTracks(trackFiles) }
            val loadedSettings by settings.settings.collectAsState()
            PubkyMapsTheme {
                loadedSettings?.let { currentSettings ->
                    AppNavigation(
                        appInfo = appInfo,
                        settings = currentSettings,
                        settingsRepository = settings,
                        loadLicences = { "[]" },
                        updates = null,
                        updatesState = null,
                        account = null,
                        links = links,
                        search = null,
                        places = null,
                        writes = null,
                        offline = null,
                        regions = null,
                        onMapDrawn = onMapDrawn,
                        lastMapView = null,
                        lastRoute = null,
                        tracks = tracks,
                        onMapRenderStats = null,
                        incomingIntents = incomingIntents,
                        onMapDestinationChange = { onMapDestination = it },
                        mapContent = { ui ->
                            latestUi = ui
                            val trackState by trackFiles.state.collectAsState()
                            val linkedState by linkedPlaces.state.collectAsState()
                            TrackFitEffect(
                                track = trackState,
                                mapTaken = false,
                                linkedPlaceGeneration = linkedState.generation,
                                closeSearch = {},
                                closeLinkedPlace = { linkedPlaces.close() },
                                clearTapped = {},
                                cardLaidOut = { CardLaidOut(0L, null) },
                                fitTrack = { opened, _ -> fittedTrackOpenings += opened.openedAt },
                            )
                            Text("Test map")
                        },
                    )
                }
            }
        }
    }

    private fun idleMain() {
        repeat(4) {
            shadowOf(Looper.getMainLooper()).idle()
            compose.waitForIdle()
        }
    }

    private fun isMapDisplayed(): Boolean = compose.onAllNodesWithText("Test map").fetchSemanticsNodes().isNotEmpty()

    @Test
    fun onNewIntentGeoLinkImmediatelyBeforeRecreationSurvivesIntoNewActivity() {
        val host = TestHost()
        MainActivity.testHost = host
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            idleMain()
            compose.onNodeWithText("Test map").assertIsDisplayed()
            host.latestUi?.onOpenYou?.invoke()
            idleMain()
            assertFalse(isMapDisplayed())

            controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417")))
            controller.recreate().visible()
            idleMain()

            assertEquals(listOf("geo:47.3769,8.5417"), openedLinkTexts)
            compose.onNodeWithText("Test map").assertIsDisplayed()
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun onNewIntentGeoLinkWhileStoppedBeforeRecreationPopsRecreatedActivityToMap() {
        val host = TestHost()
        MainActivity.testHost = host
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            idleMain()
            host.latestUi?.onOpenYou?.invoke()
            idleMain()
            assertFalse(isMapDisplayed())

            controller.pause().stop()
            controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417")))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue("Stopped activity must not consume the pending link before recreation", openedLinkTexts.isEmpty())

            controller
                .recreate()
                .start()
                .resume()
                .visible()
            idleMain()

            assertEquals(listOf("geo:47.3769,8.5417"), openedLinkTexts)
            compose.onNodeWithText("Test map").assertIsDisplayed()
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun onNewIntentTrackAndGuidanceOpenSurviveRecreation() {
        val host = TestHost()
        MainActivity.testHost = host
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            idleMain()
            host.latestUi?.onOpenYou?.invoke()
            idleMain()
            assertFalse(isMapDisplayed())

            val gpxIntent =
                Intent(Intent.ACTION_VIEW).setDataAndType(
                    Uri.parse("content://files.example/hike.gpx"),
                    "application/gpx+xml",
                )
            controller.newIntent(gpxIntent)
            controller.recreate().visible()
            idleMain()

            assertEquals(
                "Uetliberg",
                host.trackFiles.state.value
                    ?.title,
            )
            compose.onNodeWithText("Test map").assertIsDisplayed()

            host.latestUi?.onOpenYou?.invoke()
            idleMain()
            assertFalse(isMapDisplayed())
            assertFalse(host.onMapDestination)

            controller.pause().stop()
            controller.newIntent(Intent(context, MainActivity::class.java).setAction(GuidanceService.ACTION_OPEN_GUIDANCE))
            shadowOf(Looper.getMainLooper()).idle()
            assertFalse("Stopped activity must leave guidance-open queued until recreated", host.onMapDestination)

            controller
                .recreate()
                .start()
                .resume()
                .visible()
            idleMain()
            assertTrue("Recreated activity must pop back to the map on guidance notification open", host.onMapDestination)
            compose.onNodeWithText("Test map").assertIsDisplayed()
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun initialLaunchGeoIntentSurvivesRecreationBeforeStartWithoutReplayingTwice() {
        val host = TestHost()
        MainActivity.testHost = host
        val launchIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417"))
        val controller = Robolectric.buildActivity(MainActivity::class.java, launchIntent).create()
        try {
            controller.start().pause().stop()
            controller
                .recreate()
                .start()
                .resume()
                .visible()
            idleMain()

            assertEquals(listOf("geo:47.3769,8.5417"), openedLinkTexts)

            controller.recreate().visible()
            idleMain()
            assertEquals("A second recreation must not replay the initial launch intent", 1, openedLinkTexts.size)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun backToBackQueuedIntentsSurviveRecreationInOrder() {
        val host = TestHost()
        MainActivity.testHost = host
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            idleMain()
            controller.pause().stop()
            controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417")))
            controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:35.6762,139.6503")))
            controller.newIntent(
                Intent(Intent.ACTION_VIEW).setDataAndType(
                    Uri.parse("content://files.example/hike.gpx"),
                    "application/gpx+xml",
                ),
            )
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(openedLinkTexts.isEmpty())

            controller
                .recreate()
                .start()
                .resume()
                .visible()
            idleMain()

            assertEquals(listOf("geo:47.3769,8.5417", "geo:35.6762,139.6503"), openedLinkTexts)
            assertEquals(
                "Uetliberg",
                host.trackFiles.state.value
                    ?.title,
            )
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun pendingIntentQueuePreservesItemWhenWaitingCollectorIsCancelledBeforeDispatch() =
        runTest {
            val queue = PendingIntentQueue<String>()
            val dispatcher = StandardTestDispatcher(testScheduler)
            val firstDelivered = mutableListOf<String>()
            val firstJob =
                launch(dispatcher) {
                    queue.asFlow().collect { firstDelivered += it }
                }
            runCurrent()

            queue.send("geo:47.3769,8.5417")
            firstJob.cancel()
            runCurrent()
            assertTrue("Cancelled collector must not drop queued item", firstDelivered.isEmpty())

            val secondDelivered = mutableListOf<String>()
            val secondJob =
                backgroundScope.launch(dispatcher) {
                    queue.asFlow().collect { secondDelivered += it }
                }
            runCurrent()
            assertEquals(listOf("geo:47.3769,8.5417"), secondDelivered)
            secondJob.cancel()
        }

    @Test
    fun nonConfigDestroyBeforeFirstCollectionClearsPendingIntentsForNextStart() {
        val host = TestHost(initialSettings = null)
        MainActivity.testHost = host
        val launchIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417"))
        val first = Robolectric.buildActivity(MainActivity::class.java, launchIntent).setup()
        idleMain()
        assertTrue(openedLinkTexts.isEmpty())

        first.get().finish()
        first.pause().stop().destroy()

        host.settings.finishLoad()
        val relaunch = Robolectric.buildActivity(MainActivity::class.java, Intent(Intent.ACTION_MAIN)).setup()
        try {
            idleMain()
            assertTrue("Stale intent from a finished activity must not open on a later start", openedLinkTexts.isEmpty())
            assertNull(host.linkedPlaces.state.value.place)
        } finally {
            relaunch.destroy()
        }
    }

    @Test
    fun systemDestroyWithoutFinishKeepsPendingLinkForRestoredActivity() {
        val host = TestHost()
        MainActivity.testHost = host
        val first =
            Robolectric
                .buildActivity(MainActivity::class.java)
                .setup()
        idleMain()
        first.pause().stop()
        first.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417")))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(openedLinkTexts.isEmpty())

        // Android frees the stopped activity ("Don't keep activities", low memory) without finishing it
        // and keeps its saved state; the restored activity skips its own intent, so only the queue holds the link.
        val saved = Bundle()
        first.saveInstanceState(saved)
        assertFalse(first.get().isFinishing)
        first.destroy()

        val restored = Robolectric.buildActivity(MainActivity::class.java).setup(saved)
        try {
            idleMain()
            assertEquals(listOf("geo:47.3769,8.5417"), openedLinkTexts)
            idleMain()
            assertEquals("The restored activity must open the waiting link once", 1, openedLinkTexts.size)
        } finally {
            restored.destroy()
        }
    }

    /** A stopped activity holding a waiting [link], then destroyed by the system without finishing. */
    private fun systemDestroyedWithWaitingLink(link: String) {
        val first = Robolectric.buildActivity(MainActivity::class.java).setup()
        idleMain()
        first.pause().stop()
        first.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse(link)))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(openedLinkTexts.isEmpty())
        first.saveInstanceState(Bundle())
        assertFalse(first.get().isFinishing)
        first.destroy()
    }

    @Test
    fun launcherStartWithoutSavedStateAfterSystemDestroyDropsStaleLink() {
        val host = TestHost()
        MainActivity.testHost = host
        systemDestroyedWithWaitingLink("geo:47.3769,8.5417")
        // The user removed the task from recents: its saved state is gone and no onDestroy runs again,
        // while the process lives on (guidance). The next launcher start begins a new task.
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val relaunch = Robolectric.buildActivity(MainActivity::class.java, launcher).setup()
        try {
            idleMain()
            assertTrue("A new task must not open the old task's waiting link", openedLinkTexts.isEmpty())
            assertEquals(0, host.pendingActivityIntents.pendingCount())
            assertNull(host.linkedPlaces.state.value.place)
        } finally {
            relaunch.destroy()
        }
    }

    @Test
    fun linkStartWithoutSavedStateAfterSystemDestroyOpensOnlyItsOwnLink() {
        val host = TestHost()
        MainActivity.testHost = host
        systemDestroyedWithWaitingLink("geo:47.3769,8.5417")
        val relaunch =
            Robolectric
                .buildActivity(MainActivity::class.java, Intent(Intent.ACTION_VIEW, Uri.parse("geo:52.52,13.405")))
                .setup()
        try {
            idleMain()
            assertEquals(listOf("geo:52.52,13.405"), openedLinkTexts)
        } finally {
            relaunch.destroy()
        }
    }

    @Test
    fun guidanceTapStartWithoutSavedStateAfterSystemDestroyKeepsOnlyTheTap() {
        val host = TestHost()
        MainActivity.testHost = host
        systemDestroyedWithWaitingLink("geo:47.3769,8.5417")
        val tap = Intent(context, MainActivity::class.java).setAction(GuidanceService.ACTION_OPEN_GUIDANCE)
        // Created only: nothing is collected before the activity starts, so the queue shows what it kept.
        val relaunch = Robolectric.buildActivity(MainActivity::class.java, tap).create()
        try {
            assertEquals("Only the new start's own notification tap waits", 1, host.pendingActivityIntents.pendingCount())
            relaunch.start().resume().visible()
            idleMain()
            assertTrue(openedLinkTexts.isEmpty())
            assertEquals(0, host.pendingActivityIntents.pendingCount())
            compose.onNodeWithText("Test map").assertIsDisplayed()
        } finally {
            relaunch.destroy()
        }
    }

    @Test
    fun finishingWhileSecondActivityRunsKeepsPendingIntents() {
        val host = TestHost()
        MainActivity.testHost = host
        val first =
            Robolectric
                .buildActivity(MainActivity::class.java)
                .create()
                .start()
                .pause()
                .stop()
        first.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417")))
        shadowOf(Looper.getMainLooper()).idle()
        assertTrue(openedLinkTexts.isEmpty())

        val second = Robolectric.buildActivity(MainActivity::class.java).create()
        try {
            first.get().finish()
            first.destroy()
            second.start().resume().visible()
            idleMain()
            assertEquals(listOf("geo:47.3769,8.5417"), openedLinkTexts)
        } finally {
            second.destroy()
        }
    }

    @Test
    fun configChangeRebuildBeforeFirstCollectionKeepsIntentAndOpensOnce() {
        val host = TestHost(initialSettings = null)
        MainActivity.testHost = host
        val launchIntent = Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417"))
        val controller = Robolectric.buildActivity(MainActivity::class.java, launchIntent).setup()
        try {
            idleMain()
            assertTrue(openedLinkTexts.isEmpty())

            controller.recreate().visible()
            idleMain()
            assertTrue(openedLinkTexts.isEmpty())

            host.settings.finishLoad()
            idleMain()
            assertEquals(listOf("geo:47.3769,8.5417"), openedLinkTexts)

            controller.recreate().visible()
            idleMain()
            assertEquals("Second rebuild must not replay the already collected intent", 1, openedLinkTexts.size)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun fileThenLinkWhileStoppedEndsOnLink() {
        val host = TestHost()
        MainActivity.testHost = host
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            idleMain()
            controller.pause().stop()
            controller.newIntent(
                Intent(Intent.ACTION_VIEW).setDataAndType(
                    Uri.parse("content://files.example/hike.gpx"),
                    "application/gpx+xml",
                ),
            )
            controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417")))
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(openedLinkTexts.isEmpty())

            controller
                .recreate()
                .start()
                .resume()
                .visible()
            compose.waitUntil(timeoutMillis = 5_000) {
                shadowOf(Looper.getMainLooper()).idle()
                host.trackFiles.state.value != null
            }
            idleMain()

            assertEquals(listOf("geo:47.3769,8.5417"), openedLinkTexts)
            assertEquals(
                "geo:47.3769,8.5417",
                host.linkedPlaces.state.value.place
                    ?.uri,
            )
            assertTrue("Older GPX file must not fit or close the newer link", host.fittedTrackOpenings.isEmpty())
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun hundredLinksWhileStoppedKeepNewestEight() {
        val host = TestHost()
        MainActivity.testHost = host
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            idleMain()
            controller.pause().stop()
            for (i in 1..100) {
                controller.newIntent(Intent(Intent.ACTION_VIEW, Uri.parse("geo:47.3769,8.5417?q=place-$i")))
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertTrue(openedLinkTexts.isEmpty())

            controller
                .recreate()
                .start()
                .resume()
                .visible()
            idleMain()

            assertEquals((93..100).map { "geo:47.3769,8.5417?q=place-$it" }, openedLinkTexts)
        } finally {
            controller.destroy()
        }
    }

    @Test
    fun repeatedGuidanceNotificationOpensWhileStoppedCoalesceToOne() {
        val host = TestHost()
        MainActivity.testHost = host
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        try {
            idleMain()
            host.latestUi?.onOpenYou?.invoke()
            idleMain()
            assertFalse(isMapDisplayed())

            controller.pause().stop()
            repeat(10) {
                controller.newIntent(Intent(context, MainActivity::class.java).setAction(GuidanceService.ACTION_OPEN_GUIDANCE))
            }
            shadowOf(Looper.getMainLooper()).idle()
            assertEquals(1, host.pendingActivityIntents.pendingCount())
        } finally {
            controller.destroy()
        }
    }
}
