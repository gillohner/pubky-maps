package to.pubky.maps.android

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.ui.ScreenTransitions

/** A screen of the two, in the transitions the app's `NavHost` gives every screen. */
private enum class Screen { Settings, OfflineMaps }

/**
 * Moves between two screens with the app's screen transitions ([ScreenTransitions]): forward [to]
 * a screen, or back from it. TalkBack reaches a screen by its tag.
 */
private class TwoScreens(
    private val compose: ComposeContentTestRule,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
) {
    private var shown by mutableStateOf(Screen.Settings)

    /** Opens [screen], seen by the next frame though the clock is stopped. */
    fun show(screen: Screen) =
        compose.runOnUiThread {
            shown = screen
            Snapshot.sendApplyNotifications()
        }

    init {
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
                AnimatedContent(
                    targetState = shown,
                    transitionSpec = {
                        // As NavHost: forward is enter with exit, back is popEnter with popExit.
                        if (targetState.ordinal > initialState.ordinal) {
                            ScreenTransitions.enter(this) togetherWith ScreenTransitions.exit(this)
                        } else {
                            ScreenTransitions.popEnter(this) togetherWith ScreenTransitions.popExit(this)
                        }
                    },
                    label = "screens",
                ) { screen ->
                    Box(Modifier.fillMaxSize().testTag(screen.name)) { Text(screen.name) }
                }
            }
        }
        compose.waitForIdle()
    }

    fun left(screen: Screen) = compose.onNodeWithTag(screen.name).getUnclippedBoundsInRoot().left

    fun frames(count: Int) = repeat(count) { compose.mainClock.advanceTimeByFrame() }
}

/** The width of the test's window. */
private val Width = 412.dp

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class ScreenTransitionsTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun aScreenSlidesInFromTheEndByATenthAndBackOutTheSameWay() {
        val screens = TwoScreens(compose)
        compose.mainClock.autoAdvance = false
        screens.show(Screen.OfflineMaps)
        screens.frames(3)
        val early = screens.left(Screen.OfflineMaps)
        assertTrue("the new screen starts at the end's side: $early", early > 0.dp)
        assertTrue("by a tenth of the width at most: $early", early <= Width / 10)
        compose.mainClock.advanceTimeBy(1_000)
        assertEquals(0.dp, screens.left(Screen.OfflineMaps))
        compose.onNodeWithTag(Screen.Settings.name).assertDoesNotExist()

        // Back: the screen leaves towards the end, the one under it fades in where it was.
        screens.show(Screen.Settings)
        screens.frames(3)
        val leaving = screens.left(Screen.OfflineMaps)
        assertTrue("Back moves the screen towards the end: $leaving", leaving > 0.dp && leaving <= Width / 10)
        assertEquals(0.dp, screens.left(Screen.Settings))
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithTag(Screen.OfflineMaps.name).assertDoesNotExist()
    }

    @Test
    fun onAPhoneThatReadsFromTheRightItComesFromTheLeft() {
        val screens = TwoScreens(compose, LayoutDirection.Rtl)
        compose.mainClock.autoAdvance = false
        screens.show(Screen.OfflineMaps)
        screens.frames(3)
        val early = screens.left(Screen.OfflineMaps)
        assertTrue("from the left, the end in a right-to-left language: $early", early < 0.dp && early >= -Width / 10)
    }
}

/** With Android's "Remove animations" (duration scale 0), the next screen is in place on its first frames, the old one gone. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class ScreenTransitionsWithoutAnimationsTest {
    private class Scale(
        override val scaleFactor: Float,
    ) : MotionDurationScale

    @get:Rule
    val compose = createComposeRule(effectContext = Scale(0f))

    @Test
    fun theNextScreenIsThereAtOnce() {
        val screens = TwoScreens(compose)
        compose.mainClock.autoAdvance = false
        screens.show(Screen.OfflineMaps)
        // One frame to compose the change, one for the transition (which ends on its first), one to lay it out.
        screens.frames(3)
        assertEquals(0.dp, screens.left(Screen.OfflineMaps))
        compose.onNodeWithTag(Screen.Settings.name).assertDoesNotExist()
        screens.show(Screen.Settings)
        screens.frames(3)
        assertEquals(0.dp, screens.left(Screen.Settings))
        compose.onNodeWithTag(Screen.OfflineMaps.name).assertDoesNotExist()
    }
}
