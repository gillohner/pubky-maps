package to.pubky.maps.android

import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHasClickAction
import androidx.compose.ui.test.assertHasNoClickAction
import androidx.compose.ui.test.hasProgressBarRangeInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.OfflineMap
import to.pubky.maps.offline.OfflineMapStatus
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * A row of Offline maps: a tap shows its area on the map (not a tap on its buttons, not without a
 * known area); Pause and Resume start where the row's status text starts (as the route card's
 * buttons under its status), and a paused download keeps its progress bar where it stopped; a paused
 * update shows none, as MapLibre may count its pack complete.
 */
@RunWith(RobolectricTestRunner::class)
// Real text measuring: a label narrower than the button's minimum width would be centred in it.
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class OfflineMapRowTest {
    @get:Rule
    val compose = createComposeRule()

    private val paused = mutableListOf<String>()
    private val resumed = mutableListOf<String>()
    private val shown = mutableListOf<String>()

    private fun list(vararg maps: OfflineMap) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                OfflineMapsScreen(
                    OfflineMapsState.Ready(maps.toList()),
                    onDownloadArea = {},
                    onResume = { resumed += it },
                    onDelete = {},
                    onBack = {},
                    onPause = { paused += it },
                    onShow = { shown += it },
                )
            }
        }
    }

    private fun left(
        text: String,
        substring: Boolean = false,
    ): Float =
        compose
            .onNodeWithText(text, substring = substring, useUnmergedTree = true)
            .fetchSemanticsNode()
            .boundsInRoot.left

    private val anyBar = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    private fun bar(percent: Int) = hasProgressBarRangeInfo(ProgressBarRangeInfo(percent / 100f, 0f..1f))

    @Test
    fun pauseStartsUnderTheStatusTextAndPausesThatDownload() {
        list(OfflineMap("d", "Bern", 1, OfflineMapStatus.Downloading(42), 6_300_000))
        assertEquals(left("Downloading", substring = true), left("Pause"), 1f)
        compose.onNodeWithText("Pause").performClick()
        assertEquals(listOf("d"), paused)
    }

    @Test
    fun resumeStartsUnderTheStatusTextAndResumesThatDownload() {
        list(OfflineMap("b", "Lugano", 1, OfflineMapStatus.Paused(64), 9_100_000))
        assertEquals(left("Paused", substring = true), left("Resume"), 1f)
        compose.onNodeWithText("Resume").performClick()
        assertEquals(listOf("b"), resumed)
    }

    @Test
    fun aPausedDownloadKeepsItsBarWhereItStopped() {
        list(OfflineMap("b", "Lugano", 1, OfflineMapStatus.Paused(64), 9_100_000))
        compose.onNode(bar(64), useUnmergedTree = true).assertExists()
    }

    @Test
    fun aPausedUpdateShowsNoBarAsMapLibreMayCountItComplete() {
        list(OfflineMap("c", "Zürich", 1, OfflineMapStatus.Paused(99, update = true), 18_400_000))
        compose.onNode(anyBar, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Resume").assertExists()
    }

    @Test
    fun aReadyAreaHasNoBarAndNoButton() {
        list(OfflineMap("c", "Zürich", 1, OfflineMapStatus.Ready, 18_400_000))
        compose.onNode(anyBar, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Pause").assertDoesNotExist()
        compose.onNodeWithText("Resume").assertDoesNotExist()
    }

    private val zurich = AreaBounds(west = 8.448, south = 47.32, east = 8.625, north = 47.435)

    @Test
    fun aTapOnTheRowShowsThatAreaOnTheMap() {
        list(
            OfflineMap("c", "Zürich", 1, OfflineMapStatus.Ready, 18_400_000, bounds = zurich),
            OfflineMap("d", "Bern", 1, OfflineMapStatus.Downloading(42), 6_300_000, bounds = zurich),
        )
        compose.onNodeWithText("Zürich").assertHasClickAction()
        // TalkBack reads "Double-tap to show on map".
        assertEquals(
            "Show on map",
            compose
                .onNodeWithText("Zürich")
                .fetchSemanticsNode()
                .config[SemanticsActions.OnClick]
                .label,
        )
        compose.onNodeWithText("Zürich").performClick()
        assertEquals(listOf("c"), shown)
        // The row's own buttons keep their taps.
        compose.onNodeWithText("Pause").performClick()
        compose.onNodeWithContentDescription("Delete Bern").performClick()
        compose.onNodeWithText("Cancel").performClick()
        assertEquals(listOf("c"), shown)
        assertEquals(listOf("d"), paused)
        compose.onNodeWithText("Bern").performClick()
        assertEquals(listOf("c", "d"), shown)
    }

    @Test
    fun aRowWithoutAKnownAreaTakesNoTap() {
        list(OfflineMap("c", "Zürich", 1, OfflineMapStatus.Ready, 18_400_000))
        compose.onNodeWithText("Zürich").assertHasNoClickAction()
    }
}
