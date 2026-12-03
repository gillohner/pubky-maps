package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performTextInput
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.POST_MAX
import to.pubky.maps.write.PhotoPage
import to.pubky.maps.write.PhotoPageState
import to.pubky.maps.write.PreparedPhoto

/**
 * The photo's caption is the photo Post's text, so it has the Post's 2000-character limit. Its field
 * shows its count, as the description's and the Post page's do, and turns red past the limit, where
 * Post turns off, so the page says why Post is off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class PhotoPageCaptionTest {
    @get:Rule
    val compose = createComposeRule()

    private val caption = hasText("Caption (optional)") and hasSetTextAction()
    private val post = hasText("Post") and hasClickAction()
    private val inError = SemanticsMatcher.keyIsDefined(SemanticsProperties.Error)

    private fun show(initialCaption: String) {
        var state by mutableStateOf(
            PhotoPageState(
                placeName = "Conditorei Schober",
                photo = PreparedPhoto(ByteArray(0), "image/jpeg", 4, 3, keptLocation = false, removedLocation = true),
                caption = initialCaption,
            ),
        )
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                PhotoPage(
                    state,
                    onChoose = {},
                    onTake = {},
                    onAltChange = {},
                    onCaptionChange = { state = state.copy(caption = it) },
                    onPost = {},
                    onClose = {},
                )
            }
        }
    }

    @Test
    fun theCaptionCountsWhatIsTyped() {
        show("")
        compose.onNodeWithText("0\u00A0/\u00A0$POST_MAX").assertExists()
        compose.onNode(caption).performTextInput("Sunday afternoon")
        compose.onNodeWithText("16\u00A0/\u00A0$POST_MAX").assertExists()
        compose.onNode(caption.and(inError.not())).assertExists()
        compose.onNode(post).assertIsEnabled()
    }

    @Test
    fun aCaptionAtTheLimitCanBePosted() {
        show("a".repeat(POST_MAX))
        compose.onNodeWithText("$POST_MAX\u00A0/\u00A0$POST_MAX").assertExists()
        compose.onNode(caption.and(inError.not())).assertExists()
        compose.onNode(post).assertIsEnabled()
    }

    @Test
    fun aCaptionPastTheLimitSaysSoWherePostTurnsOff() {
        show("a".repeat(POST_MAX))
        compose.onNode(caption).performTextInput("!")
        compose.onNodeWithText("${POST_MAX + 1}\u00A0/\u00A0$POST_MAX").assertExists()
        compose.onNode(caption.and(inError)).assertExists()
        compose.onNode(post).assertIsNotEnabled()
    }

    /** Counted as the spec counts the Post: the whitespace around it left out, an emoji (two UTF-16 chars) one character. */
    @Test
    fun theCaptionIsCountedAsThePostIsSent() {
        show("  \uD83D\uDE00\uD83D\uDE00  ")
        compose.onNodeWithText("2\u00A0/\u00A0$POST_MAX").assertExists()
    }
}
