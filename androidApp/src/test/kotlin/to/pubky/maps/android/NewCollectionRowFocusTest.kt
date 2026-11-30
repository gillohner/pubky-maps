package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performMouseInput
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.ListChoice
import to.pubky.maps.write.ListPage
import to.pubky.maps.write.ListPageState
import to.pubky.maps.write.OwnList

/**
 * The New collection row takes the focus back when its form closes, for TalkBack and a keyboard. Its
 * ripple draws that focus only for a keyboard: after a tap on Cancel the row looks as it did before
 * it was opened, not filled grey like a press that stuck.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class NewCollectionRowFocusTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val walks = ListChoice(OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList()), holds = false)
    private val row = hasText("New collection") and hasClickAction()

    /** Touch mode after a finger, keyboard mode after a key; Robolectric itself stays in keyboard mode. */
    private class InputModes(
        start: InputMode,
    ) : InputModeManager {
        override var inputMode by mutableStateOf(start)

        override fun requestInputMode(inputMode: InputMode): Boolean {
            this.inputMode = inputMode
            return true
        }
    }

    /** Opens the page with the form closed, takes the row's picture, then opens the form and taps Cancel. */
    private fun cancelled(modes: InputModes): ImageBitmap {
        var state by mutableStateOf(ListPageState(placeName = "Conditorei Schober", lists = listOf(walks)))
        compose.setContent {
            CompositionLocalProvider(LocalInputModeManager provides modes) {
                PubkyMapsTheme(darkTheme = false) {
                    ListPage(state, {}, { state = state.copy(newOpen = it) }, {}, {}, {}, {}, {})
                }
            }
        }
        val plain = compose.onNode(row).captureToImage()
        compose.onNode(row).performClick()
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        compose.onNode(row).assertIsFocused()
        return plain
    }

    private fun ImageBitmap.sameAs(other: ImageBitmap): Boolean {
        val a = toPixelMap()
        val b = other.toPixelMap()
        return width == other.width && height == other.height && a.buffer.contentEquals(b.buffer)
    }

    private fun rowNow() = compose.onNode(row).captureToImage()

    @Test
    fun afterATapOnCancelTheFocusedRowLooksAsBeforeItWasOpened() {
        val plain = cancelled(InputModes(InputMode.Touch))
        assertTrue("the row after Cancel is drawn as focused in touch mode", rowNow().sameAs(plain))
    }

    @Test
    fun otherInteractionsStillReachTheRipple() {
        val plain = cancelled(InputModes(InputMode.Touch))
        // A pointer over the row draws its hover layer (on the same path as a press, whose ripple
        // Android draws in a view of its own that a node's picture leaves out).
        compose.onNode(row).performMouseInput { moveTo(center) }
        assertFalse("a pointer over the row draws no hover layer", rowNow().sameAs(plain))
    }

    @Test
    fun withAKeyboardTheFocusIsDrawnAndGoesWithATouch() {
        val modes = InputModes(InputMode.Keyboard)
        val plain = cancelled(modes)
        assertFalse("a keyboard user does not see where the focus went", rowNow().sameAs(plain))
        // A touch on the screen turns the phone to touch mode: the focus stays, its grey goes.
        compose.runOnIdle { modes.inputMode = InputMode.Touch }
        compose.onNode(row).assertIsFocused()
        assertTrue("the focus stays drawn after a touch", rowNow().sameAs(plain))
        // A key turns it back, and the focus shows again where it is.
        compose.runOnIdle { modes.inputMode = InputMode.Keyboard }
        assertFalse("the focus is not drawn again after a key", rowNow().sameAs(plain))
    }
}
