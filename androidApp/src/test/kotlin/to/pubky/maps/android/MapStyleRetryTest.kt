package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.StateRestorationTester
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.MapStyleRetry
import to.pubky.maps.map.rememberMapStyleRetry
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * End-to-end Compose wiring of [rememberMapStyleRetry]: snapshot flows over fallback position and
 * connection, [Lifecycle.State.STARTED], automatic retries keeping "The map could not load" up
 * until the style loads, and saving the fallback position across state restoration.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapStyleRetryTest {
    @get:Rule
    val compose = createComposeRule()

    private enum class Load { Loading, Failed, Ready }

    private val sources = ServerDefaults.lists.mapStyles(darkTheme = false)
    private var mapUrl by mutableStateOf<String?>(null)
    private var loadState by mutableStateOf(Load.Loading)
    private var connected by mutableStateOf(true)
    private val lifecycle = FakeLifecycleOwner(Lifecycle.State.STARTED)
    private lateinit var retry: MapStyleRetry

    private fun show(restoration: StateRestorationTester? = null) {
        val content = @Composable {
            CompositionLocalProvider(LocalLifecycleOwner provides lifecycle) {
                val styleRetry = rememberMapStyleRetry(sources, connected)
                retry = styleRetry
                val requestedUrl = styleRetry.current?.url
                LaunchedEffect(requestedUrl) {
                    mapUrl = requestedUrl
                    loadState = Load.Loading
                }
                LaunchedEffect(styleRetry) {
                    snapshotFlow { loadState to mapUrl }
                        .collect { (load, url) ->
                            if (url != null) {
                                when (load) {
                                    Load.Failed -> styleRetry.onStyleFailed(url)
                                    Load.Ready -> styleRetry.onStyleReady()
                                    Load.Loading -> Unit
                                }
                            }
                        }
                }
                PubkyMapsTheme {
                    MapScreen(
                        attribution = (styleRetry.current ?: sources.first()).attribution,
                        mapUnavailable = styleRetry.unavailable,
                        onRetryMap = styleRetry::retryNow,
                        onMyLocation = {},
                        onOpenSettings = {},
                        updateReady = false,
                        missing = emptySet(),
                        onTryAgain = {},
                        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers = MapLayersUi(MapLayerChoice.atStart()),
                        controls = MapControlsUi(connected = connected),
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        if (restoration != null) {
            restoration.setContent(content)
        } else {
            compose.setContent(content)
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
    }

    private fun frames() {
        repeat(2) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
    }

    private fun update(block: () -> Unit) {
        compose.runOnUiThread {
            block()
            Snapshot.sendApplyNotifications()
        }
        frames()
    }

    private fun advance(ms: Long) {
        compose.mainClock.advanceTimeBy(ms)
        frames()
    }

    private fun failCurrentStyle() {
        update { loadState = Load.Loading }
        update { loadState = Load.Failed }
    }

    private fun noticeShown(): Boolean =
        compose.onAllNodes(hasText("The map could not load"), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    @Test
    fun whenEveryStyleFailsTheMapKeepsTheNoticeUpAndRetriesAutomaticallyUntilReady() {
        show()
        assertEquals(sources[0], retry.current)
        assertFalse(noticeShown())

        // First style fails -> hands over to second without showing the blank-map notice.
        failCurrentStyle()
        assertEquals(sources[1], retry.current)
        assertFalse(noticeShown())

        // Second style fails -> every style failed, notice appears.
        failCurrentStyle()
        assertNull(retry.current)
        assertTrue(retry.unavailable)
        compose.onNodeWithText("The map could not load").assertIsDisplayed()
        compose.onNodeWithText("Retry").assertIsDisplayed()

        // Wait 1.9 s: too early for the 2 s first retry.
        advance(1_900L)
        assertNull(retry.current)

        // Past 2 s: automatic retry restarts from the first style and keeps the notice up while loading.
        advance(200L)
        assertEquals(sources[0], retry.current)
        assertTrue(retry.unavailable)
        compose.onNodeWithText("The map could not load").assertIsDisplayed()

        // Retry fails again -> next wait is 5 s, not 2 s.
        failCurrentStyle()
        failCurrentStyle()
        assertNull(retry.current)
        advance(2_500L)
        assertNull(retry.current)
        advance(2_600L)
        assertEquals(sources[0], retry.current)
        compose.onNodeWithText("The map could not load").assertIsDisplayed()

        // A style loads -> autoTrying clears and the notice disappears after its exit fade.
        update { loadState = Load.Ready }
        assertFalse(retry.unavailable)
        advance(500L)
        assertFalse(noticeShown())
    }

    @Test
    fun leavingTheMapOrLosingConnectionStopsRetriesAndResetsTheWaitOnReturn() {
        show()
        failCurrentStyle()
        failCurrentStyle()
        assertNull(retry.current)

        // Run the first automatic retry (2 s) so the next wait would be 5 s unless reset.
        advance(2_100L)
        assertEquals(sources[0], retry.current)
        failCurrentStyle()
        failCurrentStyle()
        assertNull(retry.current)

        // Off screen (e.g. Settings or background): nothing is retried even after 10 min.
        update { lifecycle.state = Lifecycle.State.CREATED }
        advance(600_000L)
        assertNull(retry.current)

        // Back on screen: wait reset to 2 s (would still be null at 2.1 s without the reset).
        update { lifecycle.state = Lifecycle.State.STARTED }
        advance(2_100L)
        assertEquals(sources[0], retry.current)

        // Fail again (now waiting 5 s) and lose connection: notice names the connection and no retry runs.
        failCurrentStyle()
        failCurrentStyle()
        update { connected = false }
        compose.onNodeWithText("The map could not load. Check your connection.").assertIsDisplayed()
        advance(600_000L)
        assertNull(retry.current)

        // Connection returns: retries after the first 2 s wait.
        update { connected = true }
        compose.onNodeWithText("The map could not load").assertIsDisplayed()
        advance(2_100L)
        assertEquals(sources[0], retry.current)
    }

    @Test
    fun manualRetryAndStateRestorationKeepTheFallbackBehaviour() {
        val restoration = StateRestorationTester(compose)
        show(restoration)

        // First style fails -> fallback moves to second and survives Settings/rotation restoration.
        failCurrentStyle()
        assertEquals(sources[1], retry.current)
        restoration.emulateSavedInstanceStateRestore()
        frames()
        assertEquals(sources[1], retry.current)

        // Second fails -> automatic retry keeps the notice up across restoration until Ready.
        failCurrentStyle()
        advance(2_100L)
        assertEquals(sources[0], retry.current)
        assertTrue(retry.unavailable)
        restoration.emulateSavedInstanceStateRestore()
        frames()
        assertEquals(sources[0], retry.current)
        assertTrue(retry.unavailable)
        compose.onNodeWithText("The map could not load").assertIsDisplayed()

        // Fail both again -> Retry button restarts immediately and clears the notice while loading.
        failCurrentStyle()
        failCurrentStyle()
        compose.onNodeWithText("Retry").performClick()
        frames()
        assertEquals(sources[0], retry.current)
        assertFalse(retry.unavailable)
        advance(500L)
        assertFalse(noticeShown())
    }
}

private class FakeLifecycleOwner(
    initial: Lifecycle.State,
) : LifecycleOwner {
    private val registry = LifecycleRegistry.createUnsafe(this).apply { currentState = initial }
    override val lifecycle: Lifecycle get() = registry

    var state: Lifecycle.State
        get() = registry.currentState
        set(value) {
            registry.currentState = value
        }
}
