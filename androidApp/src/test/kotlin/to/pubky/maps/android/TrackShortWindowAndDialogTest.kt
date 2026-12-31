package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isDialog
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureRoboImage
import com.github.takahirom.roborazzi.captureScreenRoboImage
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.Climb
import to.pubky.maps.tracks.ElevationProfile
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.TrackPanel
import to.pubky.maps.tracks.TrackSheet
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetStop
import kotlin.time.Duration.Companion.hours
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Instant

/**
 * Verifies [TrackSheet] and its travel-mode picker dialog on short split-screen / landscape
 * windows at 200 % font: when the track header + handle exceed half the sheet, the header scrolls
 * with the page so **Start** and **Directions to start** stay reachable, and [TrackModeDialog]
 * scrolls so **Walk**, **Bike**, **Car**, and **Cancel** stay usable without clipping.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class TrackShortWindowAndDialogTest {
    @get:Rule
    val compose = createComposeRule()

    private val profile =
        ElevationProfile(
            heights = List(100) { 408.0 + it * (461.0 / 99) },
            lowest = 408.0,
            highest = 869.0,
        )

    private val longClimbing =
        OpenTrack(
            track =
                Track(
                    name = "Uetliberg & Felsenegg",
                    lines =
                        listOf(
                            listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914)),
                            listOf(GeoPoint(47.3497, 8.4914), GeoPoint(47.3121, 8.5020)),
                        ),
                    started = Instant.parse("2026-11-29T08:12:00Z"),
                    duration = 1.hours + 35.minutes,
                    climb = Climb(up = 468.0, down = 7.0),
                    profile = profile,
                ),
            title = "Uetliberg & Felsenegg",
            openedAt = 1,
        )

    private val plainTrack =
        OpenTrack(
            track = Track("Uetliberg", listOf(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914)))),
            title = "Uetliberg",
            openedAt = 2,
        )

    private var shownStop by mutableStateOf(SheetStop.Full)

    private fun SemanticsNodeInteraction.assertShownWhole() {
        performScrollTo()
        val shown = getBoundsInRoot()
        val whole = getUnclippedBoundsInRoot()
        assertEquals(
            "expected full visible height ${whole.bottom - whole.top} for node, got ${shown.bottom - shown.top}",
            whole.bottom - whole.top,
            shown.bottom - shown.top,
        )
    }

    private fun showSheet(
        stop: SheetStop,
        maxHeight: Dp,
        fontScale: Float,
        track: OpenTrack = longClimbing,
        onStart: (TravelMode) -> Unit = {},
    ) {
        shownStop = stop
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme {
                    Box(Modifier.fillMaxSize()) {
                        Box(Modifier.align(Alignment.BottomCenter).height(maxHeight)) {
                            TrackSheet(
                                track = track,
                                stop = shownStop,
                                onStopChange = { shownStop = it },
                                onClosed = {},
                                frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp),
                                onStart = onStart,
                                onDirectionsToStart = {},
                                onSave = {},
                                onShare = {},
                                onReverse = {},
                                zone = TimeZone.UTC,
                            )
                        }
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun inAShortWindowAtLargeFontStartAndDirectionsToStartCanBeReachedWhole() {
        showSheet(SheetStop.Full, maxHeight = ShortWindow, fontScale = 2f)
        compose.onNodeWithText("Start").assertShownWhole()
        compose.onNodeWithText("Directions to start").assertShownWhole()
        compose.onRoot().captureRoboImage("screenshots/map-track-short-large-font-phone-light.png")
    }

    @Test
    fun inAShortWindowAtLargeFontReturningToLowestShowsHeaderAgain() {
        showSheet(SheetStop.Full, maxHeight = ShortWindow, fontScale = 2f)
        compose.onNodeWithText("Start").performScrollTo()
        shownStop = SheetStop.Lowest
        compose.waitForIdle()
        val handleBottom = compose.onNodeWithContentDescription(SHEET_HANDLE).getUnclippedBoundsInRoot().bottom
        val title = compose.onNodeWithText("Uetliberg & Felsenegg")
        val shown = title.getBoundsInRoot()
        val whole = title.getUnclippedBoundsInRoot()
        assertEquals("expected title visible height", whole.bottom - whole.top, shown.bottom - shown.top)
        assertTrue("expected title top ${whole.top} below handle $handleBottom", whole.top >= handleBottom)
    }

    @Test
    fun inANormalWindowTheTrackHeaderStaysPinnedWhileDetailsScroll() {
        showSheet(SheetStop.Full, maxHeight = 440.dp, fontScale = 2f)
        val header = compose.onNodeWithText("Uetliberg & Felsenegg")
        val beforeHeaderTop = header.getUnclippedBoundsInRoot().top
        val beforeDirectionsTop = compose.onNodeWithText("Directions to start").getUnclippedBoundsInRoot().top
        val scrollNode = compose.onNode(hasScrollAction())
        val axis = scrollNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("expected scrollable TrackDetails body in 440 dp window (axis=$axis)", (axis?.maxValue() ?: 0f) > 0f)
        compose.onNodeWithText("Directions to start").assertShownWhole()
        val afterDirectionsTop = compose.onNodeWithText("Directions to start").getUnclippedBoundsInRoot().top
        assertTrue(
            "expected Directions to start to scroll up (before=$beforeDirectionsTop, after=$afterDirectionsTop)",
            afterDirectionsTop < beforeDirectionsTop,
        )
        assertEquals(beforeHeaderTop, header.getUnclippedBoundsInRoot().top)
    }

    @Test
    fun noProfileTrackOpenedAtHalfInSingleStopShortWindowScrollsToStart() {
        showSheet(SheetStop.Half, maxHeight = 140.dp, fontScale = 2f, track = plainTrack)
        compose.onNodeWithText("Start").assertShownWhole()
        compose.onNodeWithText("Directions to start").assertShownWhole()
    }

    @Test
    fun noProfileTrackOpenedAtHalfInTwoStopShortWindowExpandsViaHandleAndScrollsToStart() {
        showSheet(SheetStop.Half, maxHeight = 180.dp, fontScale = 2f, track = plainTrack)
        compose.onNodeWithContentDescription(SHEET_HANDLE).performClick()
        compose.waitForIdle()
        assertEquals(SheetStop.Full, shownStop)
        compose.onNodeWithText("Start").assertShownWhole()
        compose.onNodeWithText("Directions to start").assertShownWhole()
    }

    @Test
    @Config(qualifiers = "w480dp-h280dp-notnight-mdpi", fontScale = 2f)
    fun trackModeDialogScrollsOnShortLandscapeLargeFontScreen() {
        val started = mutableListOf<TravelMode>()
        compose.setContent {
            PubkyMapsTheme {
                TrackPanel(plainTrack, onClose = {}, onStart = { started += it })
            }
        }
        compose.onNodeWithText("Start").performScrollTo().performClick()
        compose.onNodeWithText("Choose travel mode").assertIsDisplayed()
        val scrollNode = compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog()))
        val axis = scrollNode.fetchSemanticsNode().config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)
        assertTrue("expected scrollable TrackModeDialog body (axis=$axis)", (axis?.maxValue() ?: 0f) > 0f)
        scrollNode.performScrollToNode(hasText("Car"))
        captureScreenRoboImage("screenshots/track-mode-dialog-large-font-landscape-light.png")
        compose.onNodeWithText("Car").assertIsDisplayed().performClick()
        compose.waitForIdle()
        assertEquals(listOf(TravelMode.Car), started)
    }

    @Test
    @Config(qualifiers = "w280dp-h280dp-notnight-mdpi", fontScale = 2f)
    fun trackModeDialogCancelStaysClickableOnNarrowShortLargeFontScreen() {
        compose.setContent {
            PubkyMapsTheme {
                TrackPanel(plainTrack, onClose = {}, onStart = {})
            }
        }
        compose.onNodeWithText("Start").performScrollTo().performClick()
        compose.onNodeWithText("Choose travel mode").assertIsDisplayed()
        compose.onNode(hasScrollAction() and hasAnyAncestor(isDialog())).performScrollToNode(hasText("Bike"))
        compose.onNodeWithText("Bike").assertIsDisplayed()
        compose.onNodeWithText("Cancel").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Choose travel mode").assertDoesNotExist()
    }

    private companion object {
        val ShortWindow = 220.dp
    }
}
