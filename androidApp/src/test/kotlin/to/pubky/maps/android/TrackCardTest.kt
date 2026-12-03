package to.pubky.maps.android

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.tracks.Climb
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.TrackCard
import to.pubky.maps.tracks.Waypoint
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The track card's Directions to start: a tap routes to the start; no button without an action for
 * it. Its climb is read in words by TalkBack.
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
        compose.setContent { PubkyMapsTheme { TrackCard(hike, onClose = {}, onDirectionsToStart = { taps++ }) } }
        compose.onNodeWithText("Directions to start").performClick()
        compose.waitForIdle()
        assertEquals(1, taps)
    }

    @Test
    fun talkBackReadsTheClimbInWords() {
        val climbing = hike.copy(track = hike.track.copy(climb = Climb(up = 468.0, down = 7.0)))
        compose.setContent { PubkyMapsTheme { TrackCard(climbing, onClose = {}) } }
        compose.onNodeWithContentDescription("Track, 4.8 km, 468 m up, 7 m down").assertExists()
        compose.onNodeWithText("Track · 4.8 km · ↑\u00A0468\u00A0m ↓\u00A07\u00A0m").assertExists()
    }

    @Test
    fun noActionNoButton() {
        val waypoints =
            OpenTrack(
                track = Track(null, emptyList(), listOf(Waypoint("Waid", GeoPoint(47.39, 8.52)))),
                title = "Waypoints",
                openedAt = 1,
            )
        compose.setContent { PubkyMapsTheme { TrackCard(waypoints, onClose = {}) } }
        compose.onAllNodesWithText("Directions to start").assertCountEquals(0)
    }
}
