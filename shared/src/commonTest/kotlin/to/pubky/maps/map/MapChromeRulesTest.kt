package to.pubky.maps.map

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.camera.CameraAnimation
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.net.DefaultNetworkTracker
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.rideAlpha
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** What shows over the map when, how the camera travels, and the credits chip's words. */
@OptIn(ExperimentalCoroutinesApi::class)
class MapChromeRulesTest {
    @Test
    fun aGestureFadesTheControlsOnceItLasted250MsAndTheyComeBack400MsAfterTheMapRests() =
        runTest {
            val moving = MutableStateFlow(false)
            val faded = mutableListOf<Boolean>()
            val job = launch { fadedWhileMoving(moving).collect { faded += it } }
            runCurrent()
            assertEquals(listOf(false), faded)
            moving.value = true
            advanceTimeBy(249)
            runCurrent()
            assertEquals(listOf(false), faded, "not yet: a tap's jiggle is no move")
            advanceTimeBy(2)
            runCurrent()
            assertEquals(listOf(false, true), faded)
            moving.value = false
            advanceTimeBy(399)
            runCurrent()
            assertEquals(listOf(false, true), faded, "still away right after the map rests")
            advanceTimeBy(2)
            runCurrent()
            assertEquals(listOf(false, true, false), faded)
            job.cancel()
        }

    @Test
    fun aShortMoveFadesNothingAndAMoveAgainBeforeTheReturnKeepsThemAway() =
        runTest {
            val moving = MutableStateFlow(false)
            val faded = mutableListOf<Boolean>()
            val job = launch { fadedWhileMoving(moving).collect { faded += it } }
            runCurrent()
            moving.value = true
            advanceTimeBy(100)
            moving.value = false
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(listOf(false), faded, "a 100 ms move fades nothing")
            moving.value = true
            advanceTimeBy(300)
            moving.value = false
            advanceTimeBy(200)
            moving.value = true
            advanceTimeBy(1_000)
            runCurrent()
            assertEquals(listOf(false, true), faded, "they stay away while the user moves again")
            job.cancel()
        }

    @Test
    fun theMapsOwnRulesHoldOnlyWithoutAnAssistiveServiceWithAnimationsAndOutsideGuidance() {
        assertEquals(
            ChromeRules(fadeOnMove = true, tapHides = true),
            chromeRules(assistive = false, reducedMotion = false, guidance = false),
        )
        val none = ChromeRules(fadeOnMove = false, tapHides = false)
        assertEquals(none, chromeRules(assistive = true, reducedMotion = false, guidance = false))
        assertEquals(none, chromeRules(assistive = false, reducedMotion = true, guidance = false))
        assertEquals(none, chromeRules(assistive = false, reducedMotion = false, guidance = true))
    }

    @Test
    fun theMapAloneKeepsTheCreditsAndAPriorityOneNotice() {
        val alone = chromeShown(mapAlone = true, faded = false, turned = true)
        assertFalse(alone.bar)
        assertFalse(alone.buttons)
        assertFalse(alone.compass)
        assertFalse(alone.notice)
        assertTrue(alone.urgentNotice, "a blank map always says why")
    }

    @Test
    fun aMoveFadesTheButtonsAndTheNoticesWhileTheBarAndTheCompassStay() {
        val moving = chromeShown(mapAlone = false, faded = true, turned = true)
        assertTrue(moving.bar)
        assertTrue(moving.compass)
        assertFalse(moving.buttons)
        assertFalse(moving.notice)
        assertFalse(moving.urgentNotice)
        assertEquals(
            ChromeShown(bar = true, buttons = true, compass = false, notice = true, urgentNotice = true),
            chromeShown(false, false, false),
        )
    }

    @Test
    fun theZoomButtonsShowBySettingAndAlwaysWithAnAssistiveService() {
        assertFalse(zoomButtonsShown(setting = false, assistive = false))
        assertTrue(zoomButtonsShown(setting = true, assistive = false))
        assertTrue(zoomButtonsShown(setting = false, assistive = true))
    }

    @Test
    fun aTapOnTheEmptyMapHidesTheControlsOnlyWhileItMayAndAnotherTapBringsThemBack() {
        val chrome = MapChromeState()
        chrome.onEmptyMapTap()
        assertFalse(chrome.mapAlone, "nothing may hide yet")
        chrome.tapMayHide = true
        chrome.onEmptyMapTap()
        assertTrue(chrome.mapAlone)
        chrome.onEmptyMapTap()
        assertFalse(chrome.mapAlone)
        chrome.onEmptyMapTap()
        chrome.showControls()
        assertFalse(chrome.mapAlone, "Back brings them back")
    }

    @Test
    fun aPlaceInViewIsEasedToANearOneFlownAndAFarOneFlownLonger() {
        val view = DpSize(412.dp, 800.dp)
        assertEquals(CameraTrip.InView, cameraTrip(DpOffset(200.dp, 400.dp), view))
        assertEquals(CameraTrip.InView, cameraTrip(DpOffset(0.dp, 800.dp), view), "on the edge is in view")
        assertEquals(CameraTrip.Near, cameraTrip(DpOffset(-10.dp, 400.dp), view))
        // Three widths from the middle: 206 + 3 x 412.
        assertEquals(CameraTrip.Near, cameraTrip(DpOffset(1442.dp, 400.dp), view))
        assertEquals(CameraTrip.Far, cameraTrip(DpOffset(1443.dp, 400.dp), view))
        assertEquals(CameraTrip.Far, cameraTrip(DpOffset(200.dp, -2801.dp), view))
        assertEquals(CameraTrip.Near, cameraTrip(null, view), "a map that cannot say yet flies the short way")
        assertEquals(CameraTrip.Near, cameraTrip(DpOffset(1.dp, 1.dp), null))
    }

    @Test
    fun eachTripHasItsAnimation() {
        assertEquals(Motion.cameraToPlace, CameraTrip.InView.animation)
        assertEquals(600L, (CameraTrip.Near.animation as CameraAnimation.Fly).duration?.inWholeMilliseconds)
        assertEquals(1200L, (CameraTrip.Far.animation as CameraAnimation.Fly).duration?.inWholeMilliseconds)
    }

    @Test
    fun theChipSaysTheCopyrightCreditsShortAndMapDataSaysEveryCreditOnce() {
        val openFreeMap =
            ServerDefaults.lists
                .mapStyles(darkTheme = false)
                .first()
                .attribution
        assertEquals("©\u00A0OpenMapTiles ©\u00A0OpenStreetMap", creditsChipText(openFreeMap))
        val versaTiles = ServerDefaults.lists.mapStyles(darkTheme = false)[1].attribution
        assertEquals("©\u00A0OpenStreetMap", creditsChipText(versaTiles))
        val own = listOf(AttributionLink("My tiles", "https://tiles.example.org"))
        assertEquals("My tiles", creditsChipText(own), "a style without a © line shows its credits as they are")

        val data =
            MapDataUi(
                map = openFreeMap,
                search = listOf(ServerDefaults.photon, ServerDefaults.openStreetMap),
                routing = routeCredits(ServerDefaults.lists, null),
            )
        assertEquals(
            openFreeMap + ServerDefaults.photon + ServerDefaults.fossgisRouting + ServerDefaults.fixTheMap,
            data.links,
        )
        assertEquals(openFreeMap + ServerDefaults.fixTheMap, MapDataUi(openFreeMap).links, "Report a map error is always last")
    }

    @Test
    fun theRidingControlsFadeOverTheSpanBeforeTheSearchBar() {
        assertEquals(1f, rideAlpha(controlsTop = 500, limit = 100, span = 64))
        assertEquals(1f, rideAlpha(controlsTop = 164, limit = 100, span = 64))
        assertEquals(0.5f, rideAlpha(controlsTop = 132, limit = 100, span = 64))
        assertEquals(0f, rideAlpha(controlsTop = 100, limit = 100, span = 64))
        assertEquals(0f, rideAlpha(controlsTop = 40, limit = 100, span = 64))
    }

    @Test
    fun withoutAConnectionIsTheDefaultNetworkLostOrWithoutInternet() {
        val tracker = DefaultNetworkTracker(NetworkKind.None)
        assertFalse(tracker.connected.value)
        tracker.capabilities("wifi", internet = true, unmetered = true)
        assertTrue(tracker.connected.value)
        assertEquals(NetworkKind.Unmetered, tracker.kind.value, "the downloads read the same network")
        tracker.capabilities("wifi", internet = false)
        assertFalse(tracker.connected.value, "a default network that cannot reach the internet")
        assertEquals(NetworkKind.None, tracker.kind.value)
        tracker.capabilities("mobile", internet = true)
        tracker.lost("wifi")
        assertTrue(tracker.connected.value, "the loss of the network before is late news")
        assertEquals(NetworkKind.Metered, tracker.kind.value)
        tracker.lost("mobile")
        assertFalse(tracker.connected.value)
        assertEquals(NetworkKind.None, tracker.kind.value)
    }
}
