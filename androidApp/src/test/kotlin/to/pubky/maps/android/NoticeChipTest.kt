package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeRight
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.BUSY_TRYING_SHORTLY
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapDetailStatus
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapNotice
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.NOTICE_CHIP_TAG
import to.pubky.maps.map.PositionTrouble
import to.pubky.maps.map.STILL_NO_ANSWER
import to.pubky.maps.map.UpdateNotice
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme

private const val SOME = "Some services can't be reached"
private const val FAILED = "The map could not load"
private const val FAILED_OFFLINE = "The map could not load. Check your connection."
private const val NO_MAP = "No map of this area on this phone"
private const val UPDATE = "Update ready"
private val Homeserver = ServicePart.Homeserver.missingText
private val PubkyPlaces = ServicePart.Pinakes.missingText

/** The map's one notice chip: which notice shows, what a tap and a swipe on it do, TalkBack and the largest font. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class NoticeChipTest {
    @get:Rule
    val compose = createComposeRule()

    private var mapUnavailable by mutableStateOf(false)
    private var missing by mutableStateOf(emptySet<ServicePart>())
    private var connected by mutableStateOf(true)
    private var regions by mutableStateOf<MapRegionsUi?>(null)
    private var offered by mutableStateOf(false)
    private var retrying by mutableStateOf(emptySet<ServicePart>())
    private var busyServices by mutableStateOf(emptySet<ServicePart>())
    private var layerNotice by mutableStateOf<MapNotice.LayerStatus?>(null)
    private var guidance by mutableStateOf<GuidanceUi?>(null)

    /** What Try again does: by default only counts; a test can have it mark the parts it asks. */
    private var onTryAgain: () -> Unit = { tries++ }
    private var retries = 0
    private var tries = 0
    private var installs = 0
    private var offlineMapsOpened = 0
    private var layerTaps = 0

    private fun show(
        fontScale: Float = 1f,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides layoutDirection,
            ) {
                PubkyMapsTheme {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = false)
                                .first()
                                .attribution,
                        mapUnavailable = mapUnavailable,
                        onRetryMap = { retries++ },
                        onMyLocation = {},
                        onOpenYou = {},
                        updateReady = offered,
                        missing = missing,
                        onTryAgain = { onTryAgain() },
                        retrying = retrying,
                        busyServices = busyServices,
                        update = if (offered) UpdateNotice(onInstall = { installs++ }, onDismiss = { offered = false }) else null,
                        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers = MapLayersUi(MapLayerChoice.atStart()),
                        controls = MapControlsUi(connected = connected),
                        regions = regions,
                        guidance = guidance,
                        layerNotice = layerNotice,
                        onTapLayerNotice = { layerTaps++ },
                    ) { Box(Modifier.fillMaxSize()) }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun change(block: () -> Unit) {
        compose.runOnUiThread {
            block()
            Snapshot.sendApplyNotifications()
        }
        compose.waitForIdle()
    }

    private fun exists(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun layout(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        return layouts.single()
    }

    /**
     * The whole text is drawn: no line is cut with an ellipsis, and every line ends inside the text's
     * box and the box holds every line. (`hasVisualOverflow` is no help here: a text on one line that
     * is laid out narrower than its width reports an overflow of its width, though nothing is cut.)
     */
    private fun assertWhole(text: String) {
        val layout = layout(text)
        (0 until layout.lineCount).forEach {
            assertFalse("line $it of '$text' is cut", layout.isLineEllipsized(it))
            assertTrue("line $it of '$text' runs past its box", layout.getLineRight(it) <= layout.size.width + 0.5f)
        }
        assertFalse("'$text' is taller than its box", layout.didOverflowHeight)
        assertEquals(text, (0 until layout.lineCount).joinToString("") { text.substring(layout.getLineStart(it), layout.getLineEnd(it)) })
    }

    private fun customAction(
        text: String,
        label: String,
    ) {
        val node = compose.onNodeWithText(text).fetchSemanticsNode()
        val action = node.config[SemanticsActions.CustomActions].single { it.label == label }
        compose.runOnUiThread { action.action() }
        compose.waitForIdle()
    }

    @Test
    fun oneNoticeShowsAtATimeAndTheNextShowsWhenItLeaves() {
        mapUnavailable = true
        missing = setOf(ServicePart.Homeserver, ServicePart.Pinakes)
        offered = true
        show()
        compose.onNodeWithText(FAILED).assertIsDisplayed()
        assertFalse(exists(SOME))
        assertFalse(exists(UPDATE))
        change { mapUnavailable = false }
        compose.onNodeWithText(SOME).assertIsDisplayed()
        assertFalse(exists(FAILED))
        assertFalse(exists(UPDATE))
        change { missing = emptySet() }
        compose.onNodeWithText(UPDATE).assertIsDisplayed()
        assertFalse(exists(SOME))
    }

    @Test
    fun theMapCouldNotLoadWithRetryBesideItOnAPhone() {
        mapUnavailable = true
        show()
        assertEquals(1, layout(FAILED).lineCount)
        val note = compose.onNodeWithText(FAILED, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val retry = compose.onNodeWithText("Retry", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Retry is beside the note", retry.left >= note.right)
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun withoutAConnectionAndWithoutRegionsTheSentenceNamesTheConnection() {
        mapUnavailable = true
        connected = false
        show()
        assertWhole(FAILED_OFFLINE)
        // At the normal font Retry goes under the sentence: beside it, 'connection.' would go alone on a line.
        assertEquals(1, layout(FAILED_OFFLINE).lineCount)
        val note = compose.onNodeWithText(FAILED_OFFLINE, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val retry = compose.onNodeWithText("Retry", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Retry is under the note", retry.top >= note.bottom)
        compose.onNodeWithText("Retry").performClick()
        assertEquals(1, retries)
    }

    @Test
    fun withoutAConnectionWithRegionsABlankMapSaysThePhoneHasNoMapOfIt() {
        mapUnavailable = true
        connected = false
        regions = MapRegionsUi(offlineMode = false, onOpenOfflineMaps = { offlineMapsOpened++ })
        show()
        compose.onNodeWithText(NO_MAP).assertIsDisplayed().performClick()
        assertEquals(1, offlineMapsOpened)
        assertFalse(exists("Retry"))
    }

    @Test
    fun inOfflineModeOrWithoutAConnectionNoMissingPartIsNamed() {
        connected = false
        missing = setOf(ServicePart.Homeserver)
        show()
        assertFalse(exists(Homeserver))
    }

    @Test
    fun theMissingServicesChipOpensTheirListWithTryAgain() {
        missing = setOf(ServicePart.Homeserver, ServicePart.Pinakes, ServicePart.Search)
        show()
        // A failed search is said in the results only: two parts on the chip.
        // A real touch, as a finger's (the emulator's tap): not only the click TalkBack sends.
        compose.onNodeWithText(SOME).assertIsDisplayed().performTouchInput { click() }
        compose.waitForIdle()
        compose.onNodeWithText(Homeserver).assertIsDisplayed()
        compose.onNodeWithText(PubkyPlaces).assertIsDisplayed()
        assertFalse(exists(ServicePart.Search.missingText))
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, tries)
        // A part that answers leaves the list; once none is left the list closes.
        change { missing = setOf(ServicePart.Search) }
        assertFalse(exists("Try again"))
        assertFalse(exists(SOME))
    }

    @Test
    fun tryAgainSaysItAsksAndThenThatAPartIsStillMissing() {
        missing = setOf(ServicePart.Homeserver, ServicePart.Pinakes)
        onTryAgain = {
            tries++
            retrying = missing
        }
        show()
        compose.onNodeWithText(SOME).performClick()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, tries)
        compose.onNodeWithText("Trying again…").assertIsDisplayed().assertIsNotEnabled()
        assertFalse(exists(STILL_NO_ANSWER))
        // Pubky places answer; the homeserver fails again.
        change {
            missing = setOf(ServicePart.Homeserver)
            retrying = emptySet()
        }
        assertFalse(exists(PubkyPlaces))
        compose
            .onNodeWithText(STILL_NO_ANSWER)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        compose.onNodeWithText("Try again").assertIsEnabled()
    }

    @Test
    fun tryAgainThatBringsEveryPartBackClosesTheList() {
        missing = setOf(ServicePart.Homeserver)
        onTryAgain = { missing = emptySet() }
        show()
        compose.onNodeWithText(Homeserver).performClick()
        compose.onNodeWithText("Try again").performClick()
        compose.waitForIdle()
        assertFalse(exists("Try again"))
        assertFalse(exists(STILL_NO_ANSWER))
    }

    @Test
    fun tryAgainWhilePinakesIsBusyShowsWaitingMessageInsteadOfStillNoAnswer() {
        missing = setOf(ServicePart.Pinakes)
        onTryAgain = {
            tries++
            retrying = emptySet()
            busyServices = setOf(ServicePart.Pinakes)
        }
        show()
        compose.onNodeWithText(PubkyPlaces).performClick()
        compose.onNodeWithText("Try again").performClick()
        compose.waitForIdle()
        assertEquals(1, tries)
        compose
            .onNodeWithText(BUSY_TRYING_SHORTLY)
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        assertFalse(exists(STILL_NO_ANSWER))
        compose.onNodeWithText("Try again").assertIsEnabled()

        // Once the server answers on the scheduled retry, the panel and notice clear by themselves.
        change {
            missing = emptySet()
            busyServices = emptySet()
        }
        assertFalse(exists(BUSY_TRYING_SHORTLY))
        assertFalse(exists("Try again"))
    }

    @Test
    fun atTheLargestFontBusyWaitingMessageFitsWithoutClipping() {
        missing = setOf(ServicePart.Pinakes)
        onTryAgain = {
            retrying = emptySet()
            busyServices = setOf(ServicePart.Pinakes)
        }
        show(fontScale = 2f)
        compose.onNodeWithText(PubkyPlaces).performClick()
        compose.onNodeWithText("Try again").performClick()
        compose.waitForIdle()
        assertWhole(BUSY_TRYING_SHORTLY)
    }

    @Test
    fun aSwipePutsAwayThePartsMissingThenAndANewPartRaisesTheChipAgain() {
        missing = setOf(ServicePart.Homeserver)
        show()
        compose.onNodeWithText(Homeserver).performTouchInput { swipeRight() }
        compose.waitForIdle()
        assertFalse(exists(Homeserver))
        change { missing = setOf(ServicePart.Homeserver, ServicePart.Pinakes) }
        compose.onNodeWithText(SOME).assertIsDisplayed()
    }

    @Test
    fun talkBackHearsTheChipAndDismissesItWithAnAction() {
        missing = setOf(ServicePart.Homeserver)
        show()
        compose
            .onNodeWithText(Homeserver)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
            .assert(SemanticsMatcher("names its tap") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Show what is missing" })
        customAction(Homeserver, "Dismiss")
        assertFalse(exists(Homeserver))
    }

    @Test
    fun aSwipedChipThatComesBackWhileItFadesOutComesBackInItsPlace() {
        missing = setOf(ServicePart.Homeserver)
        show()
        val settled = compose.onNodeWithTag(NOTICE_CHIP_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
        compose.onNodeWithText(Homeserver).performTouchInput { swipeRight() }
        compose.mainClock.autoAdvance = false
        // The part answers and fails again within a frame or two of the swipe, while the chip fades out.
        repeat(2) { compose.mainClock.advanceTimeByFrame() }
        compose.runOnUiThread {
            missing = emptySet()
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeByFrame()
        compose.runOnUiThread {
            missing = setOf(ServicePart.Homeserver)
            Snapshot.sendApplyNotifications()
        }
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(Homeserver).assertIsDisplayed()
        val back = compose.onNodeWithTag(NOTICE_CHIP_TAG, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals("back where it was (${back.left} vs ${settled.left})", settled.left.value, back.left.value, 1f)
    }

    @Test
    fun theUpdateChipInstallsAndASwipePutsItAway() {
        offered = true
        show()
        compose.onNodeWithText(UPDATE).assertIsDisplayed().performClick()
        assertEquals(1, installs)
        customAction(UPDATE, "Dismiss")
        assertFalse(exists(UPDATE))
        // The dot on Settings stays while the update waits elsewhere; here the caller took it away with the offer.
        assertEquals(1, installs)
    }

    @Test
    fun atTheNormalFontEachTextTakesOneLine() {
        missing = setOf(ServicePart.Homeserver, ServicePart.Pinakes)
        show()
        assertEquals(1, layout(SOME).lineCount)
        change { missing = setOf(ServicePart.Homeserver) }
        assertEquals(1, layout(Homeserver).lineCount)
    }

    @Test
    fun atTheLargestFontAChipWrapsInsteadOfBeingCut() {
        missing = setOf(ServicePart.Homeserver)
        show(fontScale = 2f)
        // One line held 'Can't reach your homeser…'.
        assertTrue("the line wraps", layout(Homeserver).lineCount >= 2)
        assertWhole(Homeserver)
        change { missing = setOf(ServicePart.Homeserver, ServicePart.Pinakes) }
        assertWhole(SOME)
        change { mapUnavailable = true }
        assertWhole(FAILED)
        compose.onNodeWithText("Retry").assertIsDisplayed()
    }

    @Test
    fun actionWordNoticesStackActionUnderFullWidthTextWhenWrappedAtNormalFont() {
        val approxText = "The map can't follow you: only approximate location is allowed"
        val veganUnreachable = ServicePart.Vegan.missingText

        // Normal font on 412 dp phone: short notices keep their action beside them; wrapped ones put it underneath.
        offered = true
        show(fontScale = 1f)
        val updateNote1x = compose.onNodeWithText(UPDATE, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val install1x = compose.onNodeWithText("Install", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Install stays beside Update ready at 1x", install1x.left >= updateNote1x.right)

        change {
            offered = false
            layerNotice = MapNotice.LayerStatus(MapDetail.Vegan, MapDetailStatus.Unreachable)
        }
        val veganNote1x = compose.onNodeWithText(veganUnreachable, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val tryVegan1x = compose.onNodeWithText("Try again", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Try again stays beside short layer error at 1x", tryVegan1x.left >= veganNote1x.right)

        change {
            layerNotice = null
            guidance = GuidanceFixtures.ui().copy(positionTrouble = PositionTrouble.Approximate, onFixPosition = {})
        }
        val approxNote1x = compose.onNodeWithText(approxText, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val allow1x = compose.onNodeWithText("Allow", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Allow drops under wrapped approximate notice at 1x", allow1x.top >= approxNote1x.bottom)
        assertWhole(approxText)
    }

    @Test
    fun actionWordNoticesStackActionUnderFullWidthTextWhenWrappedAtLargeFont() {
        val approxText = "The map can't follow you: only approximate location is allowed"
        val locOffText = "The map can't follow you: location is off"
        val wheelchairUnreachable = ServicePart.Wheelchair.missingText

        // Largest font (200 %) on 412 dp phone: wrapped layer & guidance notices drop the action word underneath.
        offered = true
        show(fontScale = 2f)
        val updateNote2x = compose.onNodeWithText(UPDATE, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val install2x = compose.onNodeWithText("Install", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Install stays beside Update ready at 2x on 412 dp", install2x.left >= updateNote2x.right)
        assertEquals(1, layout("Install").lineCount)

        change {
            offered = false
            layerNotice = MapNotice.LayerStatus(MapDetail.Wheelchair, MapDetailStatus.Unreachable)
        }
        assertWhole(wheelchairUnreachable)
        assertEquals(1, layout("Try again").lineCount)
        val wheelNote2x = compose.onNodeWithText(wheelchairUnreachable, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val tryWheel2x = compose.onNodeWithText("Try again", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Try again drops under wrapped layer error at 2x", tryWheel2x.top >= wheelNote2x.bottom)
        assertTrue("text uses full width past Try again", wheelNote2x.right > tryWheel2x.left)
        compose.onNodeWithText("Try again", useUnmergedTree = true).performClick()
        assertEquals(1, layerTaps)

        change {
            layerNotice = null
            guidance = GuidanceFixtures.ui().copy(positionTrouble = PositionTrouble.Approximate, onFixPosition = {})
        }
        assertWhole(approxText)
        assertEquals(1, layout("Allow").lineCount)
        assertTrue("full-width text fits in at most 3 lines at 2x", layout(approxText).lineCount <= 3)
        val approxNote2x = compose.onNodeWithText(approxText, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val allow2x = compose.onNodeWithText("Allow", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Allow drops under wrapped approximate notice at 2x", allow2x.top >= approxNote2x.bottom)

        change {
            guidance = GuidanceFixtures.ui().copy(positionTrouble = PositionTrouble.LocationOff, onFixPosition = {})
        }
        assertWhole(locOffText)
        assertEquals(1, layout("Turn on").lineCount)
        val locOffNote2x = compose.onNodeWithText(locOffText, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val turnOn2x = compose.onNodeWithText("Turn on", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Turn on drops under wrapped location-off notice at 2x", turnOn2x.top >= locOffNote2x.bottom)
    }

    @Test
    fun actionWordNoticeStacksAtEndInRtlAtLargeFont() {
        val approxText = "The map can't follow you: only approximate location is allowed"
        guidance = GuidanceFixtures.ui().copy(positionTrouble = PositionTrouble.Approximate, onFixPosition = {})
        show(fontScale = 2f, layoutDirection = LayoutDirection.Rtl)
        assertWhole(approxText)
        val note = compose.onNodeWithText(approxText, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val allow = compose.onNodeWithText("Allow", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Allow drops under the note in RTL", allow.top >= note.bottom)
        assertTrue("Allow aligns to the chip end (left) in RTL", allow.left.value <= note.left.value + 1f)
    }

    @Test
    @Config(qualifiers = "w320dp-h780dp-notnight-mdpi")
    fun updateReadyStacksInstallOnNarrowPhoneAtLargeFont() {
        offered = true
        show(fontScale = 2f)
        assertWhole(UPDATE)
        assertEquals(1, layout("Install").lineCount)
        val note = compose.onNodeWithText(UPDATE, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val install = compose.onNodeWithText("Install", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Install drops under Update ready on 320 dp at 2x", install.top >= note.bottom)
    }
}

/** With "Remove animations" on, a chip shows and leaves on its first frames, and what leaves is out of TalkBack's reach. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class NoticeChipWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    private var missing by mutableStateOf(emptySet<ServicePart>())

    private fun exists(text: String) = compose.onAllNodes(hasText(text), useUnmergedTree = true).fetchSemanticsNodes().isNotEmpty()

    private fun set(parts: Set<ServicePart>) =
        compose.runOnUiThread {
            missing = parts
            Snapshot.sendApplyNotifications()
        }

    /** One frame to compose the change, one for the animation's first (and last) frame, one to lay it out. */
    private fun fewFrames() = repeat(3) { compose.mainClock.advanceTimeByFrame() }

    @Test
    fun aChipShowsAndLeavesAtOnce() {
        compose.mainClock.autoAdvance = false
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution = emptyList(),
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    missing = missing,
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        fewFrames()
        set(setOf(ServicePart.Homeserver))
        fewFrames()
        compose.onNodeWithText(Homeserver).assertIsDisplayed()
        // Another notice takes its place at once.
        set(setOf(ServicePart.Homeserver, ServicePart.Pinakes))
        fewFrames()
        compose.onNodeWithText(SOME).assertIsDisplayed()
        assertFalse(exists(Homeserver))
        set(emptySet())
        fewFrames()
        assertFalse(exists(SOME))
    }
}

/**
 * The tap targets and texts over the map when several notices wait (MapChromeTest's rule: enabled
 * nodes that take a click). Before this change, on the same states: 7 tap targets and 122 characters
 * with two missing parts and an update (the status line, a snackbar with Install and a close button),
 * 8 and 173 with the map unable to load as well.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class NoticesTapTargetsTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(mapUnavailable: Boolean) {
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = mapUnavailable,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    updateReady = true,
                    missing = setOf(ServicePart.Homeserver, ServicePart.Pinakes),
                    update = UpdateNotice(onInstall = {}, onDismiss = {}),
                    search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    layers = MapLayersUi(MapLayerChoice.atStart()),
                ) { Box(Modifier.fillMaxSize()) }
            }
        }
        compose.waitForIdle()
    }

    private fun tapTargets(): List<String> =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.OnClick) and isEnabled())
            .fetchSemanticsNodes()
            .map { node ->
                node.config.getOrNull(SemanticsProperties.ContentDescription)?.joinToString()
                    ?: node.config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }
                    ?: "?"
            }

    private fun texts(): List<String> =
        compose
            .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.Text), useUnmergedTree = true)
            .fetchSemanticsNodes()
            .flatMap { node -> node.config[SemanticsProperties.Text].map { it.text } }

    @Test
    fun twoMissingPartsAndAnUpdateAreOneChip() {
        show(mapUnavailable = false)
        val targets = tapTargets()
        val texts = texts()
        println("missing parts + update: ${targets.size} tap targets $targets; ${texts.sumOf { it.length }} characters $texts")
        assertEquals(6, targets.size)
        assertTrue(SOME in targets)
        assertEquals(listOf("Search", SOME, "© OpenMapTiles © OpenStreetMap"), texts)
        assertEquals(66, texts.sumOf { it.length })
    }

    @Test
    fun theMapUnableToLoadIsTheOneChip() {
        show(mapUnavailable = true)
        val targets = tapTargets()
        val texts = texts()
        println(
            "map cannot load + missing parts + update: ${targets.size} tap targets $targets; ${texts.sumOf {
                it.length
            }} characters $texts",
        )
        assertEquals(6, targets.size)
        assertTrue("Retry" in targets)
        assertEquals(listOf("Search", FAILED, "Retry", "© OpenMapTiles © OpenStreetMap"), texts)
        assertEquals(63, texts.sumOf { it.length })
    }
}
