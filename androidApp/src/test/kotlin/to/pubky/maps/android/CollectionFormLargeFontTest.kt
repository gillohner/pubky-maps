package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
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
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

/**
 * At 200 % font size on narrow screens (280 dp), the floating "Description (optional)" label
 * wraps onto two lines inside its notch without colliding with the "Title" character counter above
 * it across Add to collection ([ListPage]), New collection, and Edit collection. At 100 % font
 * size the field spacing stays unchanged.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
class CollectionFormLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(
        widthDp: Int,
        fontScale: Float,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides layoutDirection,
            ) {
                PubkyMapsTheme(darkTheme = false) {
                    Box(Modifier.width(widthDp.dp)) {
                        content()
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val layouts = mutableListOf<TextLayoutResult>()
        compose
            .onAllNodesWithText(text, useUnmergedTree = true)[0]
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(layouts)
        return layouts.single()
    }

    private fun assertDescriptionClearOfTitleCounter(
        counterText: String,
        expectedLines: Int,
        minGap: Dp,
    ) {
        val counterBounds = compose.onNodeWithText(counterText, useUnmergedTree = true).getUnclippedBoundsInRoot()
        val descBounds = compose.onNodeWithText("Description (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val descLayout = layoutOf("Description (optional)")
        assertEquals("expected Description (optional) line count", expectedLines, descLayout.lineCount)
        assertFalse("Description (optional) overflowed", descLayout.didOverflowHeight)
        val gap = descBounds.top - counterBounds.bottom
        assertTrue(
            "Description ($descBounds) too close to $counterText ($counterBounds): gap=$gap < $minGap",
            gap >= minGap,
        )
    }

    @Composable
    private fun ListPageNewOpen() {
        ListPage(
            state =
                ListPageState(
                    placeName = "Conditorei Schober",
                    lists = listOf(ListChoice(OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList()), holds = false)),
                    newOpen = true,
                    newName = "Cake",
                    newDescription = "Worth the walk",
                    newKept = Kept.Public,
                ),
            onToggle = {},
            onNewOpenChange = {},
            onNewNameChange = {},
            onNewDescriptionChange = {},
            onNewKeptChange = {},
            onCreate = {},
            onClose = {},
        )
    }

    @Test
    fun listPageClearsWrappedDescriptionLabelFromTitleCounterOnNarrow280dpAtLargeFont() {
        show(280, 2f) { ListPageNewOpen() }
        assertDescriptionClearOfTitleCounter("4\u00A0/\u00A0100", expectedLines = 2, minGap = 12.dp)
    }

    @Test
    fun listPageClearsWrappedDescriptionLabelInRtlOnNarrow280dpAtLargeFont() {
        show(280, 2f, LayoutDirection.Rtl) { ListPageNewOpen() }
        assertDescriptionClearOfTitleCounter("4\u00A0/\u00A0100", expectedLines = 2, minGap = 12.dp)
    }

    @Test
    fun listPageClearsOneLineDescriptionLabelOn360dpAtLargeFont() {
        show(360, 2f) { ListPageNewOpen() }
        assertDescriptionClearOfTitleCounter("4\u00A0/\u00A0100", expectedLines = 1, minGap = 12.dp)
    }

    @Test
    fun listPageKeepsZeroExtraTopAtNormalFont() {
        show(412, 1f) { ListPageNewOpen() }
        val titleBounds = compose.onNodeWithText("Title", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val titleFieldBounds = compose.onNode(hasText("Title") and hasSetTextAction()).getUnclippedBoundsInRoot()
        val counterBounds = compose.onNodeWithText("4\u00A0/\u00A0100", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val descBounds = compose.onNodeWithText("Description (optional)", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val descFieldBounds = compose.onNode(hasText("Description (optional)") and hasSetTextAction()).getUnclippedBoundsInRoot()
        assertEquals(0.dp, titleFieldBounds.top - titleBounds.top)
        assertEquals(8.dp, descBounds.top - counterBounds.bottom)
        assertEquals(0.dp, descFieldBounds.top - descBounds.top)
    }

    @Test
    fun newCollectionPageClearsWrappedDescriptionLabelFromTitleCounterOnNarrow280dpAtLargeFont() {
        show(280, 2f) {
            SavedScreen(
                state =
                    SavedScreenState(
                        places = emptyList(),
                        lists = emptyList(),
                        signedIn = true,
                        keptChoices = listOf(Kept.Phone, Kept.Private, Kept.Public),
                        defaultKept = Kept.Private,
                    ),
                onOpen = { _, _ -> },
                onBack = {},
                onCreateList = { _, _, _ -> },
            )
        }
        compose.onNodeWithText("New collection").performClick()
        compose.onNode(hasText("Title") and hasSetTextAction()).performTextInput("Cake")
        compose.onNode(hasText("Description (optional)") and hasSetTextAction()).performTextInput("Worth the walk")
        compose.waitForIdle()
        assertDescriptionClearOfTitleCounter("4\u00A0/\u00A0100", expectedLines = 2, minGap = 16.dp)
        compose.onRoot().captureRoboImage("screenshots/write-saved-new-collection-large-font-splitphone-light.png")
    }

    @Test
    fun editCollectionPageClearsWrappedDescriptionLabelFromTitleCounterOnNarrow280dpAtLargeFont() {
        val list =
            OwnList(
                uri = "phone:1",
                kept = Kept.Public,
                name = "Coffee in Zürich",
                items = emptyList(),
                description = "Morning spots in the old town",
            )
        show(280, 2f) {
            SavedScreen(
                state = SavedScreenState(places = emptyList(), lists = listOf(list), signedIn = true),
                onOpen = { _, _ -> },
                onBack = {},
                onUpdateList = { _, _ -> },
                initialCollection = list.uri,
            )
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.waitForIdle()
        assertDescriptionClearOfTitleCounter("16\u00A0/\u00A0100", expectedLines = 2, minGap = 16.dp)
        compose.onRoot().captureRoboImage("screenshots/write-saved-edit-collection-large-font-splitphone-light.png")
    }

    @Test
    fun listPage280dpLargeFontSplitPhoneShot() {
        show(280, 2f) { ListPageNewOpen() }
        compose.onRoot().captureRoboImage("screenshots/write-lists-new-form-large-font-splitphone-light.png")
    }
}
