package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.osm.NotePage
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.FoundChoices
import to.pubky.maps.write.TypedForm
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.TypedPostPage

/**
 * The button at the end of a write page's bar (Post, Send) ends 16 dp from the screen's edge (the
 * fields' margin on a phone), at the normal font and at Android's largest (200 %) on a 360 dp phone,
 * instead of sitting 4 dp from it; on a tablet the bar is centred with the fields, so Post or Send
 * ends and Close starts where the text field does, not at the screen's edges. Native graphics, so
 * text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class WritePageActionTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(
        fontScale: Float = 1f,
        page: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme { page() }
            }
        }
    }

    private val typedPost: @Composable () -> Unit = {
        TypedPostPage(
            placeName = "Conditorei Schober",
            form = TypedForm(kind = TypedKind.Review, rating = 4),
            onFormChange = {},
            choices = FoundChoices(osmArea = false, point = null),
            grant = TypedPostsGrant.Allowed,
            onPost = {},
            onSignInAgain = {},
            onClose = {},
        )
    }

    @Composable
    private fun note() =
        NotePage(
            NoteTarget(GeoPoint(47.3722, 8.5446), "Conditorei Schober"),
            "",
            onTextChange = {},
            send = null,
            onSend = {},
            onClose = {},
        )

    /** The gap between [button]'s end and the screen's right edge. */
    private fun endGap(button: String): Dp {
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        return screen.right - compose.onNodeWithText(button).getUnclippedBoundsInRoot().right
    }

    private fun assertEndGap16(button: String) = assertEquals(16f, endGap(button).value, 0.5f)

    @Test
    fun postKeepsThePageMargin() {
        show(page = typedPost)
        assertEndGap16("Post")
    }

    @Test
    fun postLinesUpWithTheTextField() {
        show(page = typedPost)
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertEquals(
            field.right.value,
            compose
                .onNodeWithText("Post")
                .getUnclippedBoundsInRoot()
                .right.value,
            0.5f,
        )
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp")
    fun postKeepsThePageMarginAtTheLargestFont() {
        show(fontScale = 2f, page = typedPost)
        assertEndGap16("Post")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletPostEndsAndCloseStartsWithTheTextField() {
        show(page = typedPost)
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        val postButton = compose.onNodeWithText("Post").getUnclippedBoundsInRoot()
        // Close's 24 dp icon is centred in its button.
        val close = compose.onNodeWithContentDescription("Close").getUnclippedBoundsInRoot()
        val closeIconStart = (close.left + close.right) / 2 - 12.dp
        assertEquals(field.right.value, postButton.right.value, 0.5f)
        assertEquals(field.left.value, closeIconStart.value, 0.5f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun onATabletASendLinesUpWithTheNotesField() {
        show { note() }
        val field = compose.onNode(hasSetTextAction()).getUnclippedBoundsInRoot()
        assertEquals(
            field.right.value,
            compose
                .onNodeWithText("Send")
                .getUnclippedBoundsInRoot()
                .right.value,
            0.5f,
        )
    }

    @Test
    fun aNotesSendKeepsThePageMargin() {
        show { note() }
        assertEndGap16("Send")
    }
}
