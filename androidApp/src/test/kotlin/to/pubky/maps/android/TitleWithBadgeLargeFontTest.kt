package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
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
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DataKind
import to.pubky.maps.config.StorageChoice
import to.pubky.maps.settings.ServersScreen
import to.pubky.maps.settings.StoredOnlineScreen
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * A settings row's badge (Public on What is stored online, Synonym on Server lists) sits at the end of
 * the title's line, or under a title too long to share its line, and the row's description below
 * keeps the row's full width at any font size.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class TitleWithBadgeLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val collectionsPublic = AppSettings().withStorage(DataKind.Lists, StorageChoice.Public)

    private fun show(
        fontScale: Float,
        screen: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                PubkyMapsTheme(darkTheme = false) { screen() }
            }
        }
    }

    private fun storedOnline(fontScale: Float) =
        show(fontScale) { StoredOnlineScreen(settings = collectionsPublic, onUpdate = {}, onBack = {}) }

    private fun servers(fontScale: Float) = show(fontScale) { ServersScreen(settings = AppSettings(), onOpenService = {}, onBack = {}) }

    private fun scrollTo(text: String) {
        compose.onAllNodes(hasScrollAction()).onFirst().performScrollToNode(hasText(text))
    }

    // The first: Tags and Posts carry a Public badge too, below Collections.
    private fun bounds(text: String): DpRect = compose.onAllNodesWithText(text, useUnmergedTree = true).onFirst().getUnclippedBoundsInRoot()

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

    private fun assertBadgeOnTitleLine(
        title: String,
        badge: String,
    ) {
        val titleBounds = bounds(title)
        val badgeBounds = bounds(badge)
        assertTrue(
            "$badge is on the line of $title (title $titleBounds, badge $badgeBounds)",
            badgeBounds.top < titleBounds.bottom && badgeBounds.bottom > titleBounds.top,
        )
        assertTrue("$badge is after $title", badgeBounds.left > titleBounds.right)
    }

    /**
     * The description is under the badge and as wide as Bookmarks' description, on a row with no badge:
     * a wrapped text is as wide as its room, so both end where their row's room ends.
     */
    private fun assertDescriptionHasTheRowsWidth(
        description: String,
        badge: String,
    ) {
        val text = bounds(description)
        val badgeBounds = bounds(badge)
        assertTrue("the description is under the badge (badge $badgeBounds, text $text)", text.top >= badgeBounds.bottom)
        val noBadge = compose.onNodeWithText("Homeserver, private.", substring = true, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals("the description is as wide as one on a row with no badge", noBadge.right.value, text.right.value, 1f)
    }

    @Test
    fun atLargeFontAPublicKindsDescriptionKeepsTheFullWidth() {
        storedOnline(fontScale = 2f)
        val description = "Public. On your homeserver, readable by anyone, marked Public in the app."
        assertBadgeOnTitleLine("Collections", "Public")
        assertDescriptionHasTheRowsWidth(description, "Public")
    }

    @Test
    fun atLargeFontASynonymServersSummaryIsOneLine() {
        servers(fontScale = 2f)
        scrollTo("Pinakes (development)")
        assertBadgeOnTitleLine("Places", "Synonym")
        assertEquals("the summary has the room of a line", 1, lines("Pinakes (development)"))
    }

    @Test
    fun atLargeFontABadgeGoesUnderATitleTooLongForItsLine() {
        servers(fontScale = 2f)
        scrollTo("Pubky Pkarr relay, then 1 more")
        val title = bounds("Finding homeservers")
        assertEquals("the title is whole on one line", 1, lines("Finding homeservers"))
        // The Synonym badge of this row: the last one above its summary.
        val summary = bounds("Pubky Pkarr relay, then 1 more")
        val synonym = compose.onAllNodesWithText("Synonym", useUnmergedTree = true)
        val badges = (0 until synonym.fetchSemanticsNodes().size).map { synonym[it].getUnclippedBoundsInRoot() }
        val own = badges.filter { it.bottom <= summary.top }.maxBy { it.top }
        assertTrue("the badge is under the title (title $title, badge $own)", own.top >= title.bottom)
        assertTrue("the badge starts where the title does (title $title, badge $own)", own.left - title.left < 16.dp)
    }

    @Test
    fun atNormalFontTheBadgeIsOnTheTitlesLineToo() {
        storedOnline(fontScale = 1f)
        assertBadgeOnTitleLine("Collections", "Public")
        assertDescriptionHasTheRowsWidth("Public. On your homeserver, readable by anyone, marked Public in the app.", "Public")
    }
}
