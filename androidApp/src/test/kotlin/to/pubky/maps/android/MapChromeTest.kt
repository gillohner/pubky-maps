package to.pubky.maps.android

import android.content.Context
import android.view.accessibility.AccessibilityManager
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import androidx.test.espresso.Espresso
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapChromeState
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.routeCredits
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The controls over the map ([to.pubky.maps.map.MapChrome]): what the idle map shows, the map alone
 * after a tap on it, the fade while the user moves it, the zoom buttons, the credits chip and its Map
 * data panel, the offline icon, and how each behaves with TalkBack.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapChromeTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val chrome = MapChromeState()
    private var controls by mutableStateOf(MapControlsUi())
    private var mapUnavailable by mutableStateOf(false)
    private var missing by mutableStateOf(emptySet<ServicePart>())
    private var myLocationTaps = 0
    private var zoomTaps = mutableListOf<String>()
    private var offlineTaps = 0
    private var mapTaps = 0

    private fun show() {
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = mapUnavailable,
                    missing = missing,
                    onRetryMap = {},
                    onMyLocation = { myLocationTaps++ },
                    onOpenSettings = {},
                    search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    layers = MapLayersUi(streetPhotos = false, onStreetPhotosChange = {}),
                    snackbarHostState = SnackbarHostState(),
                    controls = controls,
                    chrome = chrome,
                ) { Box(Modifier.fillMaxSize().background(Color.Gray).pointerInput(Unit) { detectTapGestures { mapTaps++ } }) }
            }
        }
        compose.waitForIdle()
    }

    /** What TalkBack and a finger can reach: enabled nodes that take a click, in the merged tree. */
    private fun tapTargets(): List<String> =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and isEnabled())
            .fetchSemanticsNodes()
            .map { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                    ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                    ?: "?"
            }

    /** The texts over the map, as drawn (not the labels TalkBack alone hears). */
    private fun texts(): List<String> =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }

    @Test
    fun theIdleMapHasFiveTapTargetsAndTwoTextsOf36Characters() {
        show()
        val targets = tapTargets()
        println("idle map tap targets (${targets.size}): $targets")
        assertEquals(
            setOf("Search", "Settings", "Map layers", "Show my location", "Map data: ©\u00A0OpenMapTiles ©\u00A0OpenStreetMap"),
            targets.toSet(),
        )
        assertEquals(5, targets.size)
        val texts = texts()
        println("idle map texts (${texts.size}, ${texts.sumOf { it.length }} characters): $texts")
        assertEquals(listOf("Search", "©\u00A0OpenMapTiles ©\u00A0OpenStreetMap"), texts)
        assertEquals(36, texts.sumOf { it.length })
    }

    @Test
    fun aTapOnTheEmptyMapLeavesTheMapAndTheCreditsAndAnotherTapBringsTheControlsBack() {
        show()
        compose.runOnIdle { chrome.onEmptyMapTap() }
        compose.waitForIdle()
        assertEquals(listOf("Map data: ©\u00A0OpenMapTiles ©\u00A0OpenStreetMap"), tapTargets())
        compose.runOnIdle { chrome.onEmptyMapTap() }
        compose.waitForIdle()
        assertEquals(5, tapTargets().size)
    }

    @Test
    fun backBringsTheControlsBack() {
        show()
        compose.runOnIdle { chrome.onEmptyMapTap() }
        compose.waitForIdle()
        Espresso.pressBack()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Show my location").assertIsDisplayed()
        compose.onNodeWithContentDescription("Settings").assertIsDisplayed()
    }

    @Test
    fun theMapAloneKeepsTheNoticeThatSaysWhyTheMapIsBlank() {
        mapUnavailable = true
        show()
        compose.runOnIdle { chrome.onEmptyMapTap() }
        compose.waitForIdle()
        compose.onNodeWithText("The map could not load").assertIsDisplayed()
        assertTrue("Retry is still there: ${tapTargets()}", "Retry" in tapTargets())
    }

    @Test
    fun theMapAloneTakesANoticeOfLowerPriorityAway() {
        missing = setOf(ServicePart.Homeserver)
        show()
        compose.onNodeWithText(ServicePart.Homeserver.missingText).assertIsDisplayed()
        compose.runOnIdle { chrome.onEmptyMapTap() }
        compose.waitForIdle()
        // Faded out and out of TalkBack's reach.
        assertEquals(listOf("Map data: ©\u00A0OpenMapTiles ©\u00A0OpenStreetMap"), tapTargets())
        compose.runOnIdle { chrome.onEmptyMapTap() }
        compose.waitForIdle()
        compose.onNodeWithText(ServicePart.Homeserver.missingText).assertIsDisplayed()
    }

    @Test
    fun movingTheMapFadesTheButtonsAfter250MsAndBringsThemBack400MsAfterItRests() {
        show()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { chrome.gestureMoving = true }
        compose.mainClock.advanceTimeBy(200)
        assertTrue(tapTargets().contains("Show my location"))
        compose.mainClock.advanceTimeBy(400)
        val moving = tapTargets()
        assertTrue("faded buttons take no tap: $moving", "Show my location" !in moving && "Map layers" !in moving)
        assertTrue("the bar and the credits stay: $moving", "Settings" in moving && moving.any { it.startsWith("Map data") })
        compose.runOnIdle { chrome.gestureMoving = false }
        compose.mainClock.advanceTimeBy(300)
        assertTrue("Show my location" !in tapTargets())
        compose.mainClock.advanceTimeBy(600)
        assertTrue(tapTargets().contains("Show my location"))
    }

    @Test
    fun aFadedButtonTakesNoTouchAndTheTouchReachesTheMap() {
        show()
        val myLocation = compose.onNodeWithContentDescription("Show my location").getUnclippedBoundsInRoot()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle { chrome.gestureMoving = true }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onRoot().performTouchInput {
            click(Offset(((myLocation.left + myLocation.right) / 2).toPx(), ((myLocation.top + myLocation.bottom) / 2).toPx()))
        }
        compose.mainClock.advanceTimeBy(500)
        assertEquals("the faded button took the tap", 0, myLocationTaps)
        assertEquals("the map under it got the tap", 1, mapTaps)
    }

    @Test
    fun withTalkBackNothingFadesOrHidesAndTheZoomButtonsShow() {
        val manager = ApplicationProvider.getApplicationContext<Context>().getSystemService(AccessibilityManager::class.java)
        shadowOf(manager).setEnabled(true)
        shadowOf(manager).setTouchExplorationEnabled(true)
        show()
        compose.runOnIdle {
            chrome.gestureMoving = true
            chrome.onEmptyMapTap()
        }
        compose.mainClock.advanceTimeBy(2_000)
        val targets = tapTargets()
        assertTrue("everything stays: $targets", targets.containsAll(listOf("Search", "Settings", "Map layers", "Show my location")))
        assertTrue("TalkBack takes the map's gestures: $targets", targets.containsAll(listOf("Zoom in", "Zoom out")))
    }

    @Test
    fun theZoomButtonsShowWhenSwitchedOnAndZoom() {
        controls = MapControlsUi(zoomButtons = true, onZoomIn = { zoomTaps += "in" }, onZoomOut = { zoomTaps += "out" })
        show()
        compose.onNodeWithContentDescription("Zoom in").performClick()
        compose.onNodeWithContentDescription("Zoom out").performClick()
        assertEquals(listOf("in", "out"), zoomTaps)
    }

    @Test
    fun myLocationSaysWhenTheMapFollows() {
        controls = MapControlsUi(following = true)
        show()
        val node = compose.onNodeWithContentDescription("Show my location").fetchSemanticsNode()
        assertEquals("Following", node.config.getOrNull(SemanticsProperties.StateDescription))
        compose.onNodeWithContentDescription("Show my location").performClick()
        assertEquals(1, myLocationTaps)
    }

    @Test
    fun theCreditsChipOpensMapDataWithEveryCreditAndReportAMapError() {
        show()
        compose.onNodeWithContentDescription("Map data: ©\u00A0OpenMapTiles ©\u00A0OpenStreetMap").performClick()
        compose.waitForIdle()
        for (label in listOf("OpenFreeMap", "© OpenMapTiles", "© OpenStreetMap contributors", "Report a map error")) {
            compose.onNodeWithText(label).assertIsDisplayed()
        }
        Espresso.pressBack()
        compose.waitForIdle()
        assertTrue(
            compose.onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)).fetchSemanticsNodes().none { node ->
                node.config[SemanticsProperties.Text].any { it.text == "Report a map error" }
            },
        )
    }

    @Test
    fun withoutAConnectionTheBarShowsTheOfflineIconAndSaysSearchOffline() {
        controls = MapControlsUi(connected = false, onOfflineIcon = { offlineTaps++ })
        show()
        compose.onNodeWithText("Search offline").assertIsDisplayed()
        compose.onNodeWithContentDescription("No connection").performClick()
        assertEquals(1, offlineTaps)
    }
}

/** With Android's "Remove animations" the controls never fade or hide, and a panel is open on its first frame. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapChromeAnimationsRemovedTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    private val chrome = MapChromeState()

    @Test
    fun nothingFadesOrHidesAndTheLayersPanelIsThereAtOnce() {
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenSettings = {},
                    search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    layers = MapLayersUi(streetPhotos = false, onStreetPhotosChange = {}),
                    chrome = chrome,
                ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
            }
        }
        compose.waitForIdle()
        compose.mainClock.autoAdvance = false
        compose.runOnIdle {
            chrome.gestureMoving = true
            chrome.onEmptyMapTap()
        }
        compose.mainClock.advanceTimeBy(2_000)
        compose.onNodeWithContentDescription("Show my location").assertIsDisplayed()
        compose.onNodeWithContentDescription("Settings").assertIsDisplayed()
        compose.onNodeWithContentDescription("Map layers").performSemanticsAction(SemanticsActions.OnClick)
        // The frame that takes the tap, the ones that compose and measure the panel's sheet, then its
        // move's first frame, at which it ends: the panel stands where it stays.
        repeat(5) {
            compose.mainClock.advanceTimeByFrame()
            compose.waitForIdle()
        }
        compose.onNodeWithText("Street-level photos").assertIsDisplayed()
        val bottom =
            compose
                .onNodeWithText("Street-level photos")
                .fetchSemanticsNode()
                .boundsInRoot.bottom
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(
            bottom,
            compose
                .onNodeWithText("Street-level photos")
                .fetchSemanticsNode()
                .boundsInRoot.bottom,
        )
    }
}

/** Reference screenshots of the map's controls in their states: the map alone, the zoom buttons with the compass, no connection, Map data. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
@OptIn(ExperimentalRoborazziApi::class)
class MapChromeScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val chrome = MapChromeState()

    private fun show(
        controls: MapControlsUi = MapControlsUi(),
        mapUnavailable: Boolean = false,
    ) {
        compose.setContent {
            PubkyMapsTheme {
                val dark = isSystemInDarkTheme()
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = mapUnavailable,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenSettings = {},
                    search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    layers = MapLayersUi(streetPhotos = false, onStreetPhotosChange = {}),
                    controls = controls,
                    chrome = chrome,
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)), contentAlignment = Alignment.Center) {
                        Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun alone(name: String) {
        show(mapUnavailable = true)
        compose.runOnIdle { chrome.onEmptyMapTap() }
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/$name.png")
    }

    /** Turned by 30°, so the compass shows over the zoom buttons; the map follows the user. */
    private fun tools(name: String) {
        chrome.turned = true
        show(MapControlsUi(zoomButtons = true, following = true, bearing = { 30f }))
        captureScreenRoboImage("screenshots/$name.png")
    }

    private fun offline(name: String) {
        show(MapControlsUi(connected = false))
        captureScreenRoboImage("screenshots/$name.png")
    }

    private fun mapData(name: String) {
        show()
        compose.onNodeWithContentDescription("Map data: © OpenMapTiles © OpenStreetMap").performClick()
        compose.waitForIdle()
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test fun aloneWithTheNoticePhoneLight() = alone("map-alone-phone-light")

    @Test
    @Config(qualifiers = "+night")
    fun aloneWithTheNoticePhoneDark() = alone("map-alone-phone-dark")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun aloneWithTheNoticeTabletLight() = alone("map-alone-tablet-light")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun aloneWithTheNoticeTabletDark() = alone("map-alone-tablet-dark")

    @Test
    fun aloneWithTheNoticeLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        alone("map-alone-large-font-phone-light")
    }

    @Test fun toolsPhoneLight() = tools("map-tools-phone-light")

    @Test
    @Config(qualifiers = "+night")
    fun toolsPhoneDark() = tools("map-tools-phone-dark")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun toolsTabletLight() = tools("map-tools-tablet-light")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun toolsTabletDark() = tools("map-tools-tablet-dark")

    @Test
    fun toolsLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        tools("map-tools-large-font-phone-light")
    }

    @Test fun offlinePhoneLight() = offline("map-no-connection-phone-light")

    @Test
    @Config(qualifiers = "+night")
    fun offlinePhoneDark() = offline("map-no-connection-phone-dark")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun offlineTabletLight() = offline("map-no-connection-tablet-light")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun offlineTabletDark() = offline("map-no-connection-tablet-dark")

    @Test
    fun offlineLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        offline("map-no-connection-large-font-phone-light")
    }

    @Test fun mapDataPhoneLight() = mapData("map-data-phone-light")

    @Test
    @Config(qualifiers = "+night")
    fun mapDataPhoneDark() = mapData("map-data-phone-dark")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun mapDataTabletLight() = mapData("map-data-tablet-light")

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun mapDataTabletDark() = mapData("map-data-tablet-dark")

    @Test
    fun mapDataLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        mapData("map-data-large-font-phone-light")
    }
}

/** Map data on a short window at the largest font: its rows scroll, so the last one, Report a map error, can be reached. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w800dp-h360dp-land-notnight-mdpi")
class MapDataShortWindowTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun atTheLargestFontInLandscapeReportAMapErrorCanBeReached() {
        RuntimeEnvironment.setFontScale(2f)
        val map =
            ServerDefaults.lists
                .mapStyles(darkTheme = false)
                .first()
                .attribution
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution = map,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenSettings = {},
                    search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    mapData =
                        MapDataUi(
                            map = map,
                            search = listOf(ServerDefaults.photon),
                            routing = routeCredits(ServerDefaults.lists, null),
                        ),
                ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
            }
        }
        compose.onNodeWithContentDescription("Map data", substring = true).performClick()
        compose.waitForIdle()
        val panelTop = compose.onNodeWithText("Map data").getUnclippedBoundsInRoot().top
        assertTrue("the panel's title stays on the screen ($panelTop)", panelTop >= 0.dp)
        compose.onNodeWithText("Report a map error").performScrollTo().assertIsDisplayed()
        compose.onNodeWithText("Routing: Valhalla by FOSSGIS").performScrollTo().assertIsDisplayed()
    }
}
