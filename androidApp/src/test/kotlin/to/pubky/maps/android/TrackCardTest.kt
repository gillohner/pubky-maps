package to.pubky.maps.android

import android.os.Bundle
import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat
import androidx.core.view.accessibility.AccessibilityNodeInfoCompat.AccessibilityActionCompat
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.Climb
import to.pubky.maps.tracks.ElevationProfile
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.TrackPanel
import to.pubky.maps.tracks.TrackSheet
import to.pubky.maps.tracks.Waypoint
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetStop
import kotlin.time.Duration.Companion.hours
import kotlin.time.Instant

/**
 * The track card's Directions to start and Share: a tap calls each; no button without an action for
 * it. Its climb is read in words by TalkBack, and its elevation profile as its lowest and highest
 * height; a flat track has none. A touch or a drag on the profile marks a point along the track, and
 * TalkBack moves the mark as a slider's. A recorded track's card says when it started.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class TrackCardTest {
    @get:Rule
    val compose = createComposeRule()

    private val hike =
        OpenTrack(
            track = Track("Uetliberg", listOf(listOf(GeoPoint(47.3779, 8.5403), GeoPoint(47.3497, 8.4914)))),
            title = "Uetliberg",
            openedAt = 1,
        )

    @Test
    fun directionsToStartCallsItsAction() {
        var taps = 0
        compose.setContent { PubkyMapsTheme { TrackPanel(hike, onClose = {}, onDirectionsToStart = { taps++ }) } }
        compose.onNodeWithText("Directions to start").performClick()
        compose.waitForIdle()
        assertEquals(1, taps)
    }

    @Test
    fun shareCallsItsActionAndIsNamedForWhatTheFileHolds() {
        val trims = mutableListOf<Boolean>()
        var shown by mutableStateOf(hike)
        compose.setContent { PubkyMapsTheme { TrackPanel(shown, onClose = {}, onShare = { trims += it }) } }
        compose.onNodeWithContentDescription("Share track as GPX file").performClick()
        compose.onNodeWithText("Share as GPX file?").assertIsDisplayed()
        // Any line track defaults 200 m trimming on, matching You -> Routes.
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(listOf(true), trims)

        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Share track as GPX file").performClick()
        compose.onNodeWithText("Cut first and last 200 m").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(listOf(true, false), trims)

        shown = hike.copy(track = Track(null, emptyList(), waypoints = listOf(Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914)))))
        compose.onNodeWithContentDescription("Share waypoints as GPX file").assertExists()
    }

    @Test
    fun aQuickDoubleTapOnShareCallsItsActionOnceAndWorksAgainAfterASecond() {
        var taps = 0
        compose.setContent { PubkyMapsTheme { TrackPanel(hike, onClose = {}, onShare = { taps++ }) } }
        compose.onNodeWithContentDescription("Share track as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.onNodeWithContentDescription("Share track as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(1, taps)

        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Share track as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(2, taps)
    }

    @Test
    fun aQuickDoubleTapOnTrackSheetShareCallsItsActionOnceAndWorksAgainAfterASecond() {
        var taps = 0
        compose.setContent {
            PubkyMapsTheme {
                TrackSheet(
                    hike,
                    stop = SheetStop.Half,
                    onStopChange = {},
                    onClosed = {},
                    frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp),
                    onShare = { taps++ },
                )
            }
        }
        compose.onNodeWithContentDescription("Share track as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.onNodeWithContentDescription("Share track as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(1, taps)

        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithContentDescription("Share track as GPX file").performClick()
        compose.onNodeWithText("Share").performClick()
        compose.waitForIdle()
        assertEquals(2, taps)
    }

    @Test
    fun noShareWithoutAnActionForIt() {
        compose.setContent { PubkyMapsTheme { TrackPanel(hike, onClose = {}) } }
        compose.onAllNodesWithContentDescription("Share track as GPX file").assertCountEquals(0)
    }

    @Test
    fun talkBackReadsTheClimbInWords() {
        val climbing = hike.copy(track = hike.track.copy(climb = Climb(up = 468.0, down = 7.0)))
        compose.setContent { PubkyMapsTheme { TrackPanel(climbing, onClose = {}) } }
        compose.onNodeWithContentDescription("Track, 4.8 km, 468 m up, 7 m down").assertExists()
        compose.onNodeWithText("Track\u00A0· 4.8\u00A0km\u00A0· ↑\u00A0468\u00A0m ↓\u00A07\u00A0m").assertExists()
    }

    @Test
    fun aRecordedTracksCardSaysWhenItStarted() {
        val recorded = hike.copy(track = hike.track.copy(duration = 1.hours, started = Instant.parse("2026-11-29T08:12:00Z")))
        compose.setContent { PubkyMapsTheme { TrackPanel(recorded, onClose = {}, zone = TimeZone.of("Europe/Zurich")) } }
        compose.onNodeWithText("29\u00A0Nov\u00A02026,\u00A009:12\u00A0· From\u00A0a\u00A0GPX\u00A0file").assertExists()
    }

    @Test
    fun noActionNoButton() {
        val waypoints =
            OpenTrack(
                track = Track(null, emptyList(), listOf(Waypoint("Waid", GeoPoint(47.39, 8.52)))),
                title = "Waypoints",
                openedAt = 1,
            )
        compose.setContent { PubkyMapsTheme { TrackPanel(waypoints, onClose = {}) } }
        compose.onAllNodesWithText("Directions to start").assertCountEquals(0)
    }

    private val profile = ElevationProfile(heights = List(100) { 408.0 + it * (461.0 / 99) }, lowest = 408.0, highest = 869.0)

    @Test
    fun talkBackReadsTheProfilesLowestAndHighestHeight() {
        val climbing = hike.copy(track = hike.track.copy(climb = Climb(up = 468.0, down = 7.0), profile = profile))
        compose.setContent { PubkyMapsTheme { TrackPanel(climbing, onClose = {}) } }
        compose.onNodeWithContentDescription("Elevation profile, lowest 408 m, highest 869 m").assertExists()
    }

    @Test
    fun aFlatTrackHasNoProfile() {
        val flat = hike.copy(track = hike.track.copy(climb = Climb(up = 0.4, down = 0.2), profile = profile))
        compose.setContent { PubkyMapsTheme { TrackPanel(flat, onClose = {}) } }
        compose.onAllNodesWithContentDescription("Elevation profile", substring = true).assertCountEquals(0)
        compose.onNodeWithText("Track\u00A0· 4.8\u00A0km").assertExists()
    }

    @Test
    fun aTouchOnTheProfileMarksThatPointAndADragRunsItAlong() {
        val climbing = hike.copy(track = hike.track.copy(climb = Climb(up = 468.0, down = 7.0), profile = profile))
        val marks = mutableListOf<Double>()
        compose.setContent {
            PubkyMapsTheme {
                var mark by remember { mutableStateOf<Double?>(null) }
                TrackPanel(climbing, onClose = {}, profileMark = mark, onProfileMark = {
                    marks += it
                    mark = it
                })
            }
        }
        val chart = compose.onNodeWithContentDescription("Elevation profile", substring = true)
        chart.performTouchInput { click(Offset(0f, centerY)) }
        compose.waitForIdle()
        // Its point is named: the track's start, at its lowest height.
        assertEquals(0.0, marks.last(), 0.0)
        chart.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "At 0 m, 408 m"))
        marks.clear()
        // The node is as wide as the chart and the heights' labels at its right: a quarter of its
        // width is a little more than a quarter of the chart's.
        chart.performTouchInput {
            down(Offset(width / 4f, centerY))
            moveTo(Offset(width / 2f, centerY))
            moveTo(Offset(width * 2f, centerY))
            up()
        }
        compose.waitForIdle()
        // Every move marks again, along the track; a finger past the chart's end marks its end.
        assertEquals(3, marks.size)
        assertTrue(marks[0] in 0.25..0.35 && marks[1] in 0.5..0.7)
        assertEquals(1.0, marks.last(), 0.0)
        chart.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "At 4.8 km, 869 m"))
    }

    @Test
    fun noActionNoMark() {
        val climbing = hike.copy(track = hike.track.copy(climb = Climb(up = 468.0, down = 7.0), profile = profile))
        compose.setContent { PubkyMapsTheme { TrackPanel(climbing, onClose = {}) } }
        val chart = compose.onNodeWithContentDescription("Elevation profile", substring = true)
        chart.performTouchInput { click(center) }
        chart.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        // Nor a slider TalkBack could move.
        chart.assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.ProgressBarRangeInfo))
    }

    @Test
    fun talkBackMovesTheMarkByATwentiethOfTheTrack() {
        val climbing = hike.copy(track = hike.track.copy(climb = Climb(up = 468.0, down = 7.0), profile = profile))
        val marks = mutableListOf<Double>()
        lateinit var view: View
        compose.setContent {
            view = LocalView.current
            PubkyMapsTheme {
                var mark by remember { mutableStateOf<Double?>(null) }
                TrackPanel(climbing, onClose = {}, profileMark = mark, onProfileMark = {
                    marks += it
                    mark = it
                })
            }
        }
        val chart = compose.onNodeWithContentDescription("Elevation profile", substring = true)
        chart.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "No point marked"))
        val id = chart.fetchSemanticsNode().id
        val provider = checkNotNull(view.accessibilityNodeProvider)

        fun node() = AccessibilityNodeInfoCompat.wrap(checkNotNull(provider.createAccessibilityNodeInfo(id)))

        fun offers(action: AccessibilityActionCompat) = node().actionList.any { it.id == action.id }

        fun perform(
            action: Int,
            arguments: Bundle? = null,
        ) {
            compose.runOnUiThread { assertTrue(provider.performAction(id, action, arguments)) }
            compose.waitForIdle()
        }
        // TalkBack takes it for a slider (a SeekBar) it can move forward from the start, not back.
        assertEquals("android.widget.SeekBar", node().className)
        assertTrue(offers(AccessibilityActionCompat.ACTION_SET_PROGRESS))
        assertTrue(offers(AccessibilityActionCompat.ACTION_SCROLL_FORWARD))
        assertFalse(offers(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD))

        // A swipe up moves the mark a twentieth of the track along, and its point is read.
        perform(AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD)
        assertEquals(0.05, marks.last(), 1e-6)
        chart.assert(
            SemanticsMatcher("reads the mark's height") {
                it.config.getOrNull(SemanticsProperties.StateDescription)?.endsWith(", 429 m") ==
                    true
            },
        )
        perform(AccessibilityNodeInfoCompat.ACTION_SCROLL_FORWARD)
        assertEquals(0.10, marks.last(), 1e-6)
        assertTrue(offers(AccessibilityActionCompat.ACTION_SCROLL_BACKWARD))
        perform(AccessibilityNodeInfoCompat.ACTION_SCROLL_BACKWARD)
        assertEquals(0.05, marks.last(), 1e-6)

        // Set straight to its end, the end is marked and can go no further.
        perform(
            AccessibilityActionCompat.ACTION_SET_PROGRESS.id,
            Bundle().apply { putFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE, 1f) },
        )
        assertEquals(1.0, marks.last(), 0.0)
        chart.assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "At 4.8 km, 869 m"))
        assertFalse(offers(AccessibilityActionCompat.ACTION_SCROLL_FORWARD))

        // A value that is no number is refused and leaves the mark where it is.
        compose.runOnUiThread {
            val nan = Bundle().apply { putFloat(AccessibilityNodeInfoCompat.ACTION_ARGUMENT_PROGRESS_VALUE, Float.NaN) }
            assertFalse(provider.performAction(id, AccessibilityActionCompat.ACTION_SET_PROGRESS.id, nan))
        }
        compose.waitForIdle()
        assertEquals(1.0, marks.last(), 0.0)
    }

    @Test
    fun saveButtonCallsActionAndUpdatesLabelForSavedAndWaypoints() {
        var taps = 0
        var saved by mutableStateOf(false)
        var shown by mutableStateOf(hike)
        compose.setContent {
            PubkyMapsTheme { TrackPanel(shown, onClose = {}, saved = saved, onSave = { taps++ }) }
        }
        compose.onNodeWithContentDescription("Keep track").performClick()
        assertEquals(1, taps)
        saved = true
        compose.onNodeWithContentDescription("Kept in Routes").assertExists()
        saved = false
        shown = hike.copy(track = Track(null, emptyList(), waypoints = listOf(Waypoint("Uto Kulm", GeoPoint(47.3497, 8.4914)))))
        compose.onNodeWithContentDescription("Keep waypoints").assertExists()
    }

    @Test
    fun largeFontTrackSheetOffersFullStopToRevealWrappedActions() {
        val longClimbing =
            hike.copy(
                title = "Uetliberg & Felsenegg",
                track =
                    Track(
                        "Uetliberg & Felsenegg",
                        hike.track.lines + listOf(listOf(GeoPoint(47.37, 8.54), GeoPoint(47.35, 8.49))),
                        started = Instant.parse("2026-11-29T08:12:00Z"),
                        duration = 2.hours,
                        climb = Climb(up = 468.0, down = 7.0),
                        profile = profile,
                    ),
            )
        var stop by mutableStateOf(SheetStop.Half)
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    TrackSheet(
                        track = longClimbing,
                        stop = stop,
                        onStopChange = { stop = it },
                        onClosed = {},
                        frame = SheetFrame(topSpace = 0.dp, bottomInset = 0.dp),
                        onDirectionsToStart = {},
                        onSave = {},
                        onShare = {},
                    )
                }
            }
        }
        compose.waitForIdle()
        stop = SheetStop.Full
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Share track as GPX file").assertIsDisplayed()
    }

    @Test
    fun startButtonUsesSavedModeOrAsksOnceAndMoreOpensReverseDirection() {
        val started = mutableListOf<TravelMode>()
        val selected = mutableListOf<TravelMode>()
        var reversed = 0
        var shown by mutableStateOf(hike)
        compose.setContent {
            PubkyMapsTheme {
                TrackPanel(
                    shown,
                    onClose = {},
                    onStart = { started += it },
                    onSelectMode = {
                        selected += it
                        shown = shown.copy(mode = it)
                    },
                    onReverse = { reversed++ },
                )
            }
        }
        // Unknown mode asks once (Walk, Bike, Car) and remembers the pick.
        compose.onNodeWithText("Start").performClick()
        compose.onNodeWithText("Choose travel mode").assertIsDisplayed()
        compose.onNodeWithText("Walk").assertIsDisplayed()
        compose.onNodeWithText("Bike").assertIsDisplayed()
        compose.onNodeWithText("Car").assertIsDisplayed()
        compose.onNodeWithText("Bike").performClick()
        compose.waitForIdle()
        assertEquals(listOf(TravelMode.Bike), selected)
        assertEquals(listOf(TravelMode.Bike), started)

        // Second tap uses the remembered mode without asking again.
        compose.onNodeWithText("Start").performClick()
        compose.waitForIdle()
        assertEquals(listOf(TravelMode.Bike, TravelMode.Bike), started)

        // More -> Reverse direction flips the track direction.
        compose.onNodeWithContentDescription("More").performClick()
        compose.onNodeWithText("Reverse direction").performClick()
        compose.waitForIdle()
        assertEquals(1, reversed)
    }

    @Test
    fun waypointsOnlyTrackHidesStartDirectionsAndMore() {
        val waypoints =
            OpenTrack(
                track = Track(null, emptyList(), listOf(Waypoint("Waid", GeoPoint(47.39, 8.52)))),
                title = "Waypoints",
                openedAt = 1,
            )
        compose.setContent {
            PubkyMapsTheme {
                TrackPanel(waypoints, onClose = {}, onStart = {}, onReverse = {}, onDirectionsToStart = {})
            }
        }
        compose.onAllNodesWithText("Start").assertCountEquals(0)
        compose.onAllNodesWithText("Directions to start").assertCountEquals(0)
        compose.onAllNodesWithContentDescription("More").assertCountEquals(0)
    }
}
