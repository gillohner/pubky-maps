package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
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
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

/**
 * The badge and count of a collection (Add to collection, Bookmarks): at the normal font the count sits
 * beside the badge, centred on it; at Android's largest font size (200 %) a count that would break
 * into a narrow column beside the badge ("0 / places") goes under it, on the whole width. Native
 * graphics, so text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class KeptLineLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val me = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo"

    private fun show(
        fontScale: Float,
        page: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme { page() }
            }
        }
    }

    private val addToCollection: @Composable () -> Unit = {
        ListPage(
            state =
                ListPageState(
                    placeName = "Conditorei Schober",
                    lists =
                        listOf(
                            ListChoice(OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList()), holds = false),
                            ListChoice(
                                OwnList("pubky://$me/pub/social/v1/posts/L3", Kept.Public, "Old town", (1..100).map { "geo:$it,1" }),
                                holds = false,
                            ),
                        ),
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

    private val bookmarks: @Composable () -> Unit = {
        SavedScreen(
            state =
                SavedScreenState(
                    places = emptyList(),
                    // Most are kept on the homeserver: the one on this phone carries its badge.
                    lists =
                        listOf(
                            OwnList("phone:1", Kept.Phone, "Sunday walks", emptyList()),
                            OwnList("pubky://$me/priv/social/v1/posts/L1", Kept.Private, "Cafés", listOf("geo:1,1")),
                            OwnList("pubky://$me/priv/social/v1/posts/L2", Kept.Private, "Bakeries", listOf("geo:2,2")),
                        ),
                    signedIn = true,
                ),
            onOpen = { _, _ -> },
            onBack = {},
        )
    }

    private val waitingBookmark: @Composable () -> Unit = {
        SavedScreen(
            state =
                SavedScreenState(
                    // Most are kept on the homeserver: the one on this phone carries its badge.
                    places =
                        listOf(
                            SavedRow("geo:47.36667,8.55", "Lindenhof", Kept.Phone, pending = true),
                            SavedRow("geo:47.37,8.54", "Café", Kept.Private),
                            SavedRow("geo:47.38,8.53", "Bakery", Kept.Private),
                        ),
                    lists = emptyList(),
                    signedIn = true,
                ),
            onOpen = { _, _ -> },
            onBack = {},
        )
    }

    private fun bounds(text: String): DpRect = compose.onNodeWithText(text, useUnmergedTree = true).getUnclippedBoundsInRoot()

    private fun height(rect: DpRect) = rect.bottom - rect.top

    private fun assertUnder(
        badgeText: String,
        line: String,
    ) {
        val badge = bounds(badgeText)
        val text = bounds(line)
        assertTrue("'$line' at ${text.top} under the badge ending at ${badge.bottom}", text.top >= badge.bottom)
        assertTrue("'$line' starts under the badge, at ${text.left}", text.left < badge.right)
    }

    private fun assertBesideOnOneLine(
        badgeText: String,
        line: String,
    ) {
        val badge = bounds(badgeText)
        val text = bounds(line)
        assertTrue("'$line' at ${text.left} beside the badge ending at ${badge.right}", text.left > badge.right)
        // One line of bodyMedium (20 sp): the badge's labelMedium is a line of 16.
        assertTrue("'$line' is one line, ${height(text)} beside the badge's ${height(badge)}", height(text) <= ONE_LINE + 2.dp)
        val textMiddle = (text.top + text.bottom) / 2
        val badgeMiddle = (badge.top + badge.bottom) / 2
        assertTrue("'$line' centred on the badge: $textMiddle vs $badgeMiddle", (textMiddle - badgeMiddle).value in -1f..1f)
    }

    @Test
    fun atLargeFontAddToCollectionPutsAnEmptyCollectionsCountUnderItsBadge() {
        show(2f, addToCollection)
        assertUnder("On this phone", "0 places")
    }

    @Test
    fun atLargeFontAddToCollectionPutsAFullCollectionsCountUnderItsBadge() {
        show(2f, addToCollection)
        assertUnder("Public", "Full: 100 of 100 places")
    }

    @Test
    fun atTheNormalFontAddToCollectionKeepsTheCountBesideTheBadge() {
        show(1f, addToCollection)
        assertBesideOnOneLine("On this phone", "0 places")
        assertBesideOnOneLine("Public", "Full: 100 of 100 places")
    }

    @Test
    fun atTheNormalFontTheBookmarksPageKeepsTheCountBesideTheBadge() {
        show(1f, bookmarks)
        assertBesideOnOneLine("On this phone", "0 places")
    }

    /** At 200 % on a 360 dp phone the Bookmarks page's count no longer fits beside the badge either. */
    @Config(qualifiers = "w360dp-h800dp")
    @Test
    fun atLargeFontOnANarrowPhoneTheBookmarksPagePutsTheCountUnderItsBadge() {
        show(2f, bookmarks)
        assertUnder("On this phone", "0 places")
    }

    /** A bookmark waiting to be sent says so under its badge, not cut to "Not sen…" beside it. */
    @Config(qualifiers = "w360dp-h800dp")
    @Test
    fun atLargeFontOnANarrowPhoneAWaitingBookmarkSaysSoUnderItsBadge() {
        show(2f, waitingBookmark)
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        assertUnder("On this phone", "Not sent yet")
    }

    @Test
    fun atTheNormalFontAWaitingBookmarkSaysSoBesideItsBadge() {
        show(1f, waitingBookmark)
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        assertBesideOnOneLine("On this phone", "Not sent yet")
    }

    private companion object {
        /** A line of bodyMedium at the normal font. */
        val ONE_LINE = 20.dp
    }
}
