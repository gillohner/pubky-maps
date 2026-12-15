package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.offline.OfflineMap
import to.pubky.maps.offline.OfflineMapStatus
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.ui.PubkyMapsTheme

/** A custom area downloading, whose share the test moves on; the ring's share as TalkBack reads it. */
private class Downloading(
    private val compose: ComposeContentTestRule,
) {
    private var percent by mutableStateOf(20)

    init {
        compose.setContent {
            PubkyMapsTheme {
                OfflineMapsScreen(
                    OfflineMapsState.Ready(listOf(OfflineMap("d", "Bern", 1, OfflineMapStatus.Downloading(percent), 6_300_000))),
                    onDownloadArea = {},
                    onResume = {},
                    onDelete = {},
                    onBack = {},
                )
            }
        }
        compose.waitForIdle()
    }

    fun moveTo(next: Int) =
        compose.runOnUiThread {
            percent = next
            Snapshot.sendApplyNotifications()
        }

    fun share(): Float =
        compose
            .onNode(SemanticsMatcher.keyIsDefined(SemanticsProperties.ProgressBarRangeInfo), useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsProperties.ProgressBarRangeInfo]
            .current

    fun frames(count: Int) = repeat(count) { compose.mainClock.advanceTimeByFrame() }
}

/** The download's ring follows a new share with a spring, as the spec's "A download's progress" says, and TalkBack hears it. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class DownloadRingTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun theRingMovesOnToANewShare() {
        val area = Downloading(compose)
        assertEquals(0.2f, area.share(), 0.001f)
        compose.mainClock.autoAdvance = false
        area.moveTo(60)
        area.frames(3)
        val between = area.share()
        assertTrue("the ring moves on instead of stepping: $between", between > 0.2f && between < 0.6f)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0.6f, area.share(), 0.001f)
    }
}

/** With Android's "Remove animations", the ring shows the new share at once. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class DownloadRingWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    @Test
    fun theRingIsAtTheNewShareOnItsFirstFrames() {
        val area = Downloading(compose)
        compose.mainClock.autoAdvance = false
        area.moveTo(60)
        area.frames(3)
        assertEquals(0.6f, area.share(), 0.001f)
    }
}
