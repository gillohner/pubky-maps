package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
import org.junit.Assert.assertEquals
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
import to.pubky.maps.write.PENDING_CLOCK_TAG
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

/**
 * A row's facts with the clock of what waits to be sent ("1 place · not sent yet"): the clock stands
 * before the first word and the lines after the first start under it, on the whole width, instead of
 * a column beside the clock with the clock centred on all its lines (200 % font on a 280 dp split
 * screen). A wrapped line never starts with the dot between two facts. Native graphics, so text is
 * measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
class PendingFactsLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val pk = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"
    private val waiting = "1 place\u00A0· not sent yet"

    private fun show(
        fontScale: Float,
        direction: LayoutDirection = LayoutDirection.Ltr,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides direction,
            ) {
                PubkyMapsTheme { Bookmarks() }
            }
        }
        compose.waitForIdle()
    }

    /** Most collections are private; one on this phone and one public wait to be sent, both with covers. */
    @Composable
    private fun Bookmarks() =
        SavedScreen(
            state =
                SavedScreenState(
                    places = listOf(SavedRow("https://www.openstreetmap.org/node/1", "Bakery", Kept.Private)),
                    lists =
                        listOf(
                            OwnList("pubky://$pk/pub/pubky.app/lists/a", Kept.Private, "Bakeries", listOf("geo:1,1")),
                            OwnList("pubky://$pk/pub/pubky.app/lists/b", Kept.Private, "Cafés", listOf("geo:2,2")),
                            OwnList(
                                "phone:1",
                                Kept.Phone,
                                "Hikes",
                                listOf("geo:3,3"),
                                pending = true,
                                coverImage = "pubky://$pk/pub/pubky.app/files/cover-1",
                            ),
                            OwnList(
                                "pubky://$pk/pub/pubky.app/lists/c",
                                Kept.Public,
                                "Old town",
                                emptyList(),
                                pending = true,
                                coverImage = "pubky://$pk/pub/pubky.app/files/cover-2",
                            ),
                        ),
                    signedIn = true,
                ),
            onOpen = { _, _ -> },
            onBack = {},
        )

    private fun layoutOf(text: String): TextLayoutResult {
        val node = compose.onNodeWithText(text, useUnmergedTree = true).fetchSemanticsNode()
        val results = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action!!(results)
        return results.single()
    }

    /** The first waiting row's clock (Hikes), in dp; mdpi, so a px of the text's layout is a dp. */
    private fun clock(): DpRect = compose.onAllNodesWithTag(PENDING_CLOCK_TAG, useUnmergedTree = true)[0].getUnclippedBoundsInRoot()

    /** The clock stands on the first line of [facts], centred on it, just before the first word. */
    private fun assertClockBeforeTheFirstWord(
        facts: DpRect,
        layout: TextLayoutResult,
    ) {
        val clock = clock()
        val lineCentre = facts.top.value + (layout.getLineTop(0) + layout.getLineBottom(0)) / 2
        assertEquals("the clock is centred on the first line", lineCentre, (clock.top.value + clock.bottom.value) / 2, 1f)
        val first = layout.getBoundingBox(0)
        val gap =
            if (layout.getParagraphDirection(0) == ResolvedTextDirection.Ltr) {
                facts.left.value + first.left - clock.right.value
            } else {
                clock.left.value - (facts.left.value + first.right)
            }
        assertTrue("the clock stands just before the first word, $gap dp from it", gap in 0f..8f)
    }

    private fun assertWrapsUnderTheClock(direction: LayoutDirection) {
        val badge = compose.onNodeWithText("On this phone", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val title = compose.onNodeWithText("Hikes", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val facts = compose.onNodeWithText(waiting, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("'$waiting' at ${facts.top} goes under the badge ending at ${badge.bottom}", facts.top >= badge.bottom)
        // The facts take the column's whole width, where the row's title starts, not a column beside the clock.
        if (direction == LayoutDirection.Ltr) {
            assertEquals("'$waiting' starts under the title's start", title.left.value, facts.left.value, 1f)
        } else {
            assertEquals("'$waiting' starts under the title's start", title.right.value, facts.right.value, 1f)
        }
        val layout = layoutOf(waiting)
        assertTrue("'$waiting' wraps at 200 %: ${layout.lineCount} lines", layout.lineCount >= 2)
        assertClockBeforeTheFirstWord(facts, layout)
        if (direction == LayoutDirection.Ltr) {
            // The second line starts under the clock: the clock takes room on the first line only.
            val second = facts.left.value + layout.getBoundingBox(layout.getLineStart(1)).left
            assertEquals("the second line starts under the clock", clock().left.value, second, 1f)
        }
    }

    @Test
    fun pendingFactsWrapUnderTheClockAtLargeFontOnSplitScreen() {
        show(2f)
        compose.onRoot().captureRoboImage("screenshots/write-saved-pending-large-font-splitphone-light.png")
        assertWrapsUnderTheClock(LayoutDirection.Ltr)
    }

    @Config(qualifiers = "w280dp-h915dp-night-mdpi")
    @Test
    fun pendingFactsWrapUnderTheClockAtLargeFontOnSplitScreenInDark() {
        show(2f)
        compose.onRoot().captureRoboImage("screenshots/write-saved-pending-large-font-splitphone-dark.png")
        assertWrapsUnderTheClock(LayoutDirection.Ltr)
    }

    @Test
    fun pendingFactsWrapUnderTheClockInRtl() {
        show(2f, LayoutDirection.Rtl)
        compose.onRoot().captureRoboImage("screenshots/write-saved-pending-large-font-splitphone-rtl-light.png")
        assertWrapsUnderTheClock(LayoutDirection.Rtl)
    }

    /** At the normal font on a phone the facts take one line beside the badge, the clock before them, as before. */
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    @Test
    fun pendingFactsStayOnOneLineBesideTheBadgeAtTheNormalFont() {
        show(1f)
        val badge = compose.onNodeWithText("On this phone", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val facts = compose.onNodeWithText(waiting, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("'$waiting' at ${facts.left} beside the badge ending at ${badge.right}", facts.left > badge.right)
        val layout = layoutOf(waiting)
        assertEquals("'$waiting' is one line", 1, layout.lineCount)
        assertClockBeforeTheFirstWord(facts, layout)
        assertTrue("one line of bodyMedium: ${facts.bottom - facts.top}", facts.bottom - facts.top <= 22.dp)
    }

    /**
     * At 200 % on a split screen "0 places · not sent yet" (Old town) wraps after "places": the dot stays
     * at the end of the first line, so the second does not start with it as a list mark would.
     */
    @Test
    fun aWrappedFactsLineNeverStartsWithTheDot() {
        show(2f)
        val nodes = compose.onAllNodesWithText("not sent yet", substring = true, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("both waiting rows show their facts", 2, nodes.size)
        for (node in nodes) {
            val results = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action!!(results)
            val layout = results.single()
            val text = layout.layoutInput.text.text
            assertTrue("'$text' wraps at 200 %", layout.lineCount >= 2)
            for (line in 1 until layout.lineCount) {
                val start = text.substring(layout.getLineStart(line), layout.getLineEnd(line))
                assertTrue("line ${line + 1} of '$text' starts with the dot: '$start'", !start.trimStart().startsWith("·"))
            }
        }
    }

    /**
     * Add to collection, from a place page: a collection not sent yet has the clock and the same facts
     * line as on Bookmarks, so at 200 % its dot does not start the second line either.
     */
    @Test
    fun theAddToCollectionPickerShowsAWaitingCollectionAsBookmarksDoes() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    ListPage(
                        state =
                            ListPageState(
                                placeName = "Bakery",
                                lists =
                                    listOf(
                                        ListChoice(OwnList("phone:1", Kept.Phone, "Old town", emptyList(), pending = true), holds = false),
                                    ),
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
            }
        }
        compose.waitForIdle()
        compose.onAllNodesWithTag(PENDING_CLOCK_TAG, useUnmergedTree = true).assertCountEquals(1)
        val layout = layoutOf("0 places\u00A0· not sent yet")
        assertTrue("it wraps at 200 %", layout.lineCount >= 2)
        val text = layout.layoutInput.text.text
        val second = text.substring(layout.getLineStart(1))
        assertTrue("the second line '$second' does not start with the dot", !second.trimStart().startsWith("·"))
    }
}
