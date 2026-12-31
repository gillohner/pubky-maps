package to.pubky.maps.android

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.OfflineMap
import to.pubky.maps.offline.OfflineMapStatus
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * A custom area's row of Offline maps, the region rows' own: one control at its end (the ring with
 * Pause or Resume, or the menu of a done area), a tap that shows a done area on the map and opens
 * the menu otherwise, Cancel download without a question and Delete with one, and the row's state
 * for TalkBack.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class OfflineMapRowTest {
    @get:Rule
    val compose = createComposeRule()

    private val paused = mutableListOf<String>()
    private val resumed = mutableListOf<String>()
    private val shown = mutableListOf<String>()
    private val deleted = mutableListOf<String>()

    private fun list(vararg maps: OfflineMap) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                OfflineMapsScreen(
                    OfflineMapsState.Ready(maps.toList()),
                    onDownloadArea = {},
                    onResume = { resumed += it },
                    onDelete = { deleted += it },
                    onBack = {},
                    onPause = { paused += it },
                    onShow = { shown += it },
                )
            }
        }
    }

    private fun tapLabel(text: String) =
        compose
            .onNodeWithText(text, substring = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.OnClick]
            .label

    private val zurich = AreaBounds(west = 8.448, south = 47.32, east = 8.625, north = 47.435)

    private val anyRange = SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo)

    @Test
    fun aDownloadEndsInItsRingWithPauseAndSaysItsShareOnceInItsState() {
        list(OfflineMap("d", "Bern", 1, OfflineMapStatus.Downloading(42), 6_300_000))
        // TalkBack hears the share with the row's state; the ring adds no range beside it.
        compose
            .onNodeWithText("Bern")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "Downloading, 42 %"))
        compose.onNode(anyRange, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("6.3 MB so far", substring = true).assertExists()
        compose.onNodeWithContentDescription("Pause the download of Bern").performClick()
        assertEquals(listOf("d"), paused)
    }

    @Test
    fun aPausedDownloadEndsInItsRingWithResume() {
        list(OfflineMap("b", "Lugano", 1, OfflineMapStatus.Paused(64), 9_100_000))
        compose.onNodeWithText("Paused\u00A0· 9.1 MB so far").assertExists()
        compose.onNodeWithContentDescription("Resume the download of Lugano").performClick()
        assertEquals(listOf("b"), resumed)
    }

    @Test
    fun aTapOnADownloadOpensItsMenuAndCancelDropsItWithoutAQuestion() {
        list(OfflineMap("d", "Bern", 1, OfflineMapStatus.Downloading(42), 6_300_000, bounds = zurich))
        assertEquals("Options", tapLabel("Bern"))
        compose.onNodeWithText("Bern").performClick()
        compose.onNodeWithText("Pause").assertExists()
        compose.onNodeWithText("Cancel download").performClick()
        assertEquals(listOf("d"), deleted)
    }

    @Test
    fun aPausedUpdateIsDeletedWithAQuestionNotCancelled() {
        list(OfflineMap("c", "Zürich", 1, OfflineMapStatus.Paused(99, update = true), 18_400_000, bounds = zurich))
        compose.onNodeWithText("Update paused: parts may be missing offline").assertExists()
        // No share for TalkBack either: MapLibre may count the update's pack complete.
        compose.onNode(anyRange, useUnmergedTree = true).assertDoesNotExist()
        compose.onNodeWithText("Zürich").assert(SemanticsMatcher.keyNotDefined(SemanticsProperties.StateDescription))
        compose.onNodeWithContentDescription("Resume the download of Zürich").assertExists()
        compose.onNodeWithText("Zürich").performClick()
        compose.onNodeWithText("Cancel download").assertDoesNotExist()
        compose.onNodeWithText("Show on map").assertExists()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(emptyList<String>(), deleted)
        compose.onNodeWithText("Delete this offline map?").assertExists()
    }

    @Test
    fun aTapOnADoneAreaShowsItOnTheMapAndItsMenuDeletesAfterAsking() {
        list(OfflineMap("c", "Zürich", 1, OfflineMapStatus.Ready, 18_400_000, bounds = zurich))
        // TalkBack reads "Double-tap to show on map", and the row's state.
        assertEquals("Show on map", tapLabel("Zürich"))
        compose
            .onNodeWithText("Zürich")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On this phone"))
        compose.onNodeWithText("Zürich").performClick()
        assertEquals(listOf("c"), shown)
        compose.onNodeWithContentDescription("More for Zürich").performClick()
        compose.onNodeWithText("Delete").performClick()
        compose.onNodeWithText("Delete this offline map?").assertExists()
        compose.onNodeWithText("Delete").performClick()
        assertEquals(listOf("c"), deleted)
    }

    @Test
    fun aDoneAreaWithoutAKnownAreaOpensItsMenuWithoutShowOnMap() {
        list(OfflineMap("c", "Zürich", 1, OfflineMapStatus.Ready, 18_400_000))
        assertEquals("Options", tapLabel("Zürich"))
        compose.onNodeWithText("Zürich").performClick()
        compose.onNodeWithText("Show on map").assertDoesNotExist()
        compose.onNodeWithText("Delete").assertExists()
    }

    @Test
    fun anAreaStoppedAtTheLimitSaysWhy() {
        list(OfflineMap("a", "Genève", 1, OfflineMapStatus.TooLarge, 50_200_000))
        compose.onNodeWithText("Stopped at 50.2 MB: too large for one download").assertExists()
        compose.onNodeWithContentDescription("More for Genève").assertExists()
    }
}
