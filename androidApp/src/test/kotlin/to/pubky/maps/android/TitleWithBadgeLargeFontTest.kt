package to.pubky.maps.android

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onFirst
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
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
import to.pubky.maps.settings.TitleWithBadge
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.BadgeTone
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
        direction: LayoutDirection = LayoutDirection.Ltr,
        screen: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalLayoutDirection provides direction,
            ) {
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

    private fun assertRowMatchesBottom(drawn: Dp) {
        val row = compose.onNodeWithTag("row").getUnclippedBoundsInRoot()
        assertTrue("row ${row.bottom} covers drawn bottom $drawn", row.bottom >= drawn)
        assertTrue("row ${row.bottom} ends where drawn content does, $drawn", row.bottom - drawn < 4.dp)
    }

    /** A parent asking for the row's intrinsic height gets the beside-title height when both fit. */
    @Test
    fun theIntrinsicHeightIsTheHeightBesideTheTitleWhenBothFit() {
        show(fontScale = 1f) {
            Row(Modifier.width(380.dp).height(IntrinsicSize.Min).testTag("row")) {
                TitleWithBadge("Collections", "Public", badgeIcon = AppIcons.Public, badgeTone = BadgeTone.Public)
            }
        }
        assertBadgeOnTitleLine("Collections", "Public")
        assertRowMatchesBottom(maxOf(bounds("Collections").bottom, bounds("Public").bottom))
    }

    /** A parent asking for max intrinsic height also gets the beside-title height when both fit. */
    @Test
    fun theMaxIntrinsicHeightIsTheHeightBesideTheTitleWhenBothFit() {
        show(fontScale = 1f) {
            Row(Modifier.width(380.dp).height(IntrinsicSize.Max).testTag("row")) {
                TitleWithBadge("Places", "Synonym")
            }
        }
        assertBadgeOnTitleLine("Places", "Synonym")
        assertRowMatchesBottom(maxOf(bounds("Places").bottom, bounds("Synonym").bottom))
    }

    /** When the title is too long to share the line, min and max intrinsic height match the under-title layout. */
    @Test
    fun theIntrinsicHeightMatchesUnderTitleWhenTheTitleDoesNotFit() {
        show(fontScale = 2f) {
            Row(Modifier.width(240.dp).height(IntrinsicSize.Min).testTag("row")) {
                TitleWithBadge("Finding homeservers", "Synonym")
            }
        }
        val title = bounds("Finding homeservers")
        val badge = bounds("Synonym")
        assertTrue("the badge is under the title (title $title, badge $badge)", badge.top >= title.bottom)
        assertRowMatchesBottom(badge.bottom)
    }

    @Test
    fun theMaxIntrinsicHeightMatchesUnderTitleWhenTheTitleDoesNotFit() {
        show(fontScale = 2f) {
            Row(Modifier.width(240.dp).height(IntrinsicSize.Max).testTag("row")) {
                TitleWithBadge("Finding homeservers", "Synonym")
            }
        }
        val title = bounds("Finding homeservers")
        val badge = bounds("Synonym")
        assertTrue("the badge is under the title (title $title, badge $badge)", badge.top >= title.bottom)
        assertRowMatchesBottom(badge.bottom)
    }

    /** Without a width bound (horizontal scroll) and with intrinsic height, the badge stays beside on one line. */
    @Test
    fun withoutAWidthLimitTheBadgeStaysBesideTheTitleOnOneLine() {
        show(fontScale = 1f) {
            Row(Modifier.horizontalScroll(rememberScrollState()).height(IntrinsicSize.Min).testTag("row")) {
                TitleWithBadge("Places", "Synonym")
            }
        }
        assertBadgeOnTitleLine("Places", "Synonym")
        assertEquals("the title stays on one line", 1, lines("Places"))
        assertRowMatchesBottom(maxOf(bounds("Places").bottom, bounds("Synonym").bottom))
    }

    /** A zero-width parent falls back to the under-title branch without overflowing constraints. */
    @Test
    fun zeroWidthFallsBackWithoutCrashing() {
        show(fontScale = 1f) {
            Row(Modifier.width(0.dp).height(IntrinsicSize.Min).testTag("row")) {
                TitleWithBadge("Places", "Synonym")
            }
        }
        val row = compose.onNodeWithTag("row").getUnclippedBoundsInRoot()
        assertTrue("row has positive height (${row.bottom - row.top})", row.bottom > row.top)
    }

    /** In RTL, a fitted badge sits to the left of the title and keeps the single-line intrinsic height. */
    @Test
    fun inRtlTheIntrinsicHeightIsBesideTheTitle() {
        show(fontScale = 1f, direction = LayoutDirection.Rtl) {
            Row(Modifier.width(380.dp).height(IntrinsicSize.Min).testTag("row")) {
                TitleWithBadge("Places", "Synonym")
            }
        }
        val title = bounds("Places")
        val badge = bounds("Synonym")
        assertTrue("badge on title line in RTL (title $title, badge $badge)", badge.top < title.bottom && badge.bottom > title.top)
        assertTrue("badge is left of title in RTL (title $title, badge $badge)", badge.right < title.left)
        assertRowMatchesBottom(maxOf(title.bottom, badge.bottom))
    }
}
