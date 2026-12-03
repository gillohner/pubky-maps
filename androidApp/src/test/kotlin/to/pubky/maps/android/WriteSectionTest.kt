package to.pubky.maps.android

import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.ListChoice
import to.pubky.maps.write.ListPage
import to.pubky.maps.write.ListPageState
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnTag
import to.pubky.maps.write.TagPage
import to.pubky.maps.write.TagPageState

/**
 * The group titles of the write pages ("Your tags", "Suggested", "Your collections", "New collection") are headings
 * for TalkBack, as Settings', Bookmarks' and Offline maps' group titles are, so a screen reader can
 * jump between the groups.
 */
@RunWith(RobolectricTestRunner::class)
class WriteSectionTest {
    @get:Rule
    val compose = createComposeRule()

    private fun assertHeading(text: String) {
        compose.onAllNodes(isHeading() and hasText(text)).assertCountEquals(1)
    }

    @Test
    fun theTagPagesGroupTitlesAreHeadings() {
        compose.setContent {
            PubkyMapsTheme {
                TagPage(
                    state =
                        TagPageState(
                            placeName = "Conditorei Schober",
                            mine = listOf(OwnTag("https://www.openstreetmap.org/node/1", "cozy")),
                            suggestions = listOf("cafe"),
                        ),
                    onTextChange = {},
                    onAdd = {},
                    onRemove = {},
                    onRetry = {},
                    onClose = {},
                )
            }
        }
        assertHeading("Your tags (tap to remove)")
        assertHeading("Suggested")
        // A tag chip is not a heading.
        compose.onAllNodesWithText("cafe").assertCountEquals(1)
        compose.onAllNodes(isHeading() and hasText("cafe")).assertCountEquals(0)
    }

    @Test
    fun addToCollectionsGroupTitleIsAHeading() {
        val list = OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList())
        compose.setContent {
            PubkyMapsTheme {
                ListPage(
                    state = ListPageState(placeName = "Conditorei Schober", lists = listOf(ListChoice(list, holds = false))),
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
        assertHeading("Your collections")
    }

    @Test
    fun theNewCollectionFormsTitleIsAHeading() {
        compose.setContent {
            PubkyMapsTheme {
                ListPage(
                    state = ListPageState(placeName = "Conditorei Schober", lists = emptyList(), newKept = Kept.Private),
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
        assertHeading("New collection")
    }
}
