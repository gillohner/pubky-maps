package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.input.InputMode
import androidx.compose.ui.input.InputModeManager
import androidx.compose.ui.platform.LocalInputModeManager
import androidx.compose.ui.test.assertIsFocused
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.captureRoboImage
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

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"
private const val TABLET_LIGHT = "w1280dp-h800dp-notnight-mdpi"
private const val TABLET_DARK = "w1280dp-h800dp-night-mdpi"

/**
 * Add to collection after New collection was opened and Cancel tapped with a finger: the New
 * collection row has the focus again (for TalkBack) but is drawn as on a page just opened, with no
 * grey focus layer.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ListPageAfterCancelScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val touchMode =
        object : InputModeManager {
            override val inputMode = InputMode.Touch

            override fun requestInputMode(inputMode: InputMode) = inputMode == InputMode.Touch
        }

    private fun capture(file: String) {
        var state by mutableStateOf(
            ListPageState(
                placeName = "Conditorei Schober",
                lists =
                    listOf(
                        ListChoice(OwnList("phone:2", Kept.Phone, "Coffee", listOf("geo:1,2")), holds = true),
                        ListChoice(OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList()), holds = false),
                    ),
                newKept = Kept.Private,
            ),
        )
        compose.setContent {
            CompositionLocalProvider(LocalInputModeManager provides touchMode) {
                PubkyMapsTheme {
                    ListPage(state, {}, { state = state.copy(newOpen = it) }, {}, {}, {}, {}, {})
                }
            }
        }
        val row = hasText("New collection") and hasClickAction()
        compose.onNode(row).performClick()
        compose.onNode(hasText("Cancel") and hasClickAction()).performClick()
        compose.onNode(row).assertIsFocused()
        compose.onRoot().captureRoboImage("screenshots/$file.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun phoneLight() = capture("write-lists-after-cancel-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun phoneDark() = capture("write-lists-after-cancel-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun tabletLight() = capture("write-lists-after-cancel-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun tabletDark() = capture("write-lists-after-cancel-tablet-dark")
}
