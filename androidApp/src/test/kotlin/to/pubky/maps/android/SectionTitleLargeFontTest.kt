package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onLast
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.place.SectionAction
import to.pubky.maps.place.SectionActionInset
import to.pubky.maps.place.SectionTitle
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * [SectionTitle] keeps its action (e.g. Typed posts -> Add) on its line while it fits there on
 * one line; at 200 % font a title too long for that ("In 1 collection" beside "Add to collection")
 * stays whole and the action goes under it, its icon in line with the title's start. Native
 * graphics, so text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class SectionTitleLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(fontScale: Float) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme {
                    Column(Modifier.fillMaxSize()) {
                        SectionTitle(
                            text = "In 1 collection",
                            action = { SectionAction(AppIcons.AddToList, "Add to collection") {} },
                            actionInset = SectionActionInset,
                        )
                        SectionTitle(
                            text = "Posts",
                            action = { SectionAction(AppIcons.Post, "Write a post") {} },
                            actionInset = SectionActionInset,
                        )
                    }
                }
            }
        }
    }

    private fun lines(text: String): Int {
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        return layouts.single().lineCount
    }

    private fun bounds(text: String): DpRect = compose.onAllNodesWithText(text, useUnmergedTree = true).onLast().getUnclippedBoundsInRoot()

    @Test
    fun atLargeFontTheActionGoesUnderAWholeTitle() {
        show(fontScale = 2f)
        assertEquals("the title is on one line, no word broken", 1, lines("In 1 collection"))
        val title = bounds("In 1 collection")
        val action = bounds("Add to collection")
        assertTrue("the action is under the title (title ${title.bottom}, action ${action.top})", action.top >= title.bottom)
        // The button's icon (18 sp, drawn 30 dp at 200 %, then 8 dp) starts where the title's text does.
        assertEquals("the icon starts in line with the title", title.left.value, (action.left - 38.dp).value, 1f)
    }

    @Test
    fun atNormalFontTheActionStaysBesideTheTitle() {
        show(fontScale = 1f)
        assertEquals(1, lines("In 1 collection"))
        val title = bounds("In 1 collection")
        val action = bounds("Add to collection")
        assertTrue("the action is on the title's line", action.top < title.bottom && action.bottom > title.top)
        assertTrue("the action is after the title", action.left > title.right)
    }

    @Test
    fun atLargeFontAShortTitleKeepsItsActionBesideIt() {
        show(fontScale = 2f)
        val title = bounds("Posts")
        val action = bounds("Write a post")
        assertTrue("Write a post is on the line of Posts", action.top < title.bottom && action.bottom > title.top)
    }
}
