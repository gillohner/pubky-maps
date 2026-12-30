package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.isHeading
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.settings.LicencesScreen
import to.pubky.maps.settings.OpenInAppsScreen
import to.pubky.maps.settings.parseLicences
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState

/** The width the columns of Settings, Bookmarks and Account are capped at (`PageWidth`). */
private val ListWidth = 720.dp

/**
 * On a tablet the bar of a page whose list is capped and centred (Settings and its pages, Bookmarks)
 * is capped and centred with it, as a write page's is: the back arrow sits over the rows' start and
 * the share button ends where they do, not at the screen's edges, 280 dp away. On a phone the bar
 * is the usual one, the arrow 16 dp from the screen's edge. Open-source licences is capped with them.
 * A navigation bar at the screen's side moves bar and list alike, so they keep one centre.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w1280dp-h800dp")
class PageBarTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private fun showOpenIn() {
        compose.setContent {
            PubkyMapsTheme { OpenInAppsScreen(AppSettings(), onUpdate = {}, onBack = {}) }
        }
    }

    private fun showBookmarkedPlaces() {
        val place = "https://www.openstreetmap.org/node/1"
        val row = SavedRow(place, "Conditorei Schober", Kept.Private, point = GeoPoint(47.37, 8.54), summary = "Café")
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    SavedScreenState(places = listOf(row), lists = emptyList(), signedIn = true),
                    onOpen = { _, _ -> },
                    onBack = {},
                    onShareFile = {},
                )
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
    }

    /** Where the capped list's rows start their text and icons (its edge plus the 16 dp page margin). */
    private fun rowsStart(): Dp {
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        return (screen.right - screen.left - ListWidth) / 2 + 16.dp
    }

    /** The 24 dp icon of an icon button, centred in its 48 dp button. */
    private fun SemanticsNodeInteraction.iconStart(): Dp {
        val button = getUnclippedBoundsInRoot()
        return (button.left + button.right) / 2 - 12.dp
    }

    private fun SemanticsNodeInteraction.iconEnd(): Dp = iconStart() + 24.dp

    @Test
    fun aSettingsPagesBackArrowStartsOverItsRows() {
        showOpenIn()
        val back = compose.onNodeWithContentDescription("Back").iconStart()
        val intro = compose.onNodeWithText("Switch off the ones you never use", substring = true).getUnclippedBoundsInRoot().left
        assertEquals(rowsStart().value, back.value, 0.5f)
        assertEquals(intro.value, back.value, 0.5f)
    }

    @Test
    fun theBookmarksBarLinesUpWithItsRows() {
        showBookmarkedPlaces()
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        assertEquals(rowsStart().value, compose.onNodeWithContentDescription("Back").iconStart().value, 0.5f)
        // The title over the rows' names (40 dp after their icons), the share button's icon ending
        // where the rows end.
        assertEquals(
            (rowsStart() + 40.dp).value,
            compose
                .onNode(isHeading())
                .getUnclippedBoundsInRoot()
                .left.value,
            0.5f,
        )
        val share = compose.onNodeWithContentDescription("Share bookmarks as GPX file").iconEnd()
        assertEquals((screen.right - rowsStart()).value, share.value, 0.5f)
    }

    @Test
    fun theLicencesListAndItsBarAreCentredAsTheOtherSettingsPages() {
        compose.setContent {
            PubkyMapsTheme { LicencesScreen(libraries = parseLicences(SAMPLE_LICENCES_JSON), onBack = {}) }
        }
        compose.waitForIdle()
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        val listStart = (screen.right - screen.left - ListWidth) / 2
        assertEquals(rowsStart().value, compose.onNodeWithContentDescription("Back").iconStart().value, 0.5f)
        // A row keeps the list's own 20 dp margin inside the column: the name starts there and the
        // version on its line ends there, not at the screen's edges 300 dp away.
        val name = compose.onNodeWithText("AboutLibraries Core Library", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val version = compose.onNodeWithText("15.3.0", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertEquals((listStart + 20.dp).value, name.left.value, 0.5f)
        assertEquals((listStart + ListWidth - 20.dp).value, version.right.value, 0.5f)
    }

    @Test
    fun aSideNavigationBarPadsTheColumnAsItPadsTheBar() {
        // A navigation bar on the screen's start side (a tablet turned, some launchers): the bar and
        // the column both move off it and keep one centre, so the back arrow still starts over the
        // rows, in the middle of what the navigation bar leaves.
        val sideBar = 48.dp
        compose.runOnUiThread { WindowCompat.setDecorFitsSystemWindows(compose.activity.window, false) }
        showOpenIn()
        compose.runOnUiThread {
            val px = (sideBar.value * compose.activity.resources.displayMetrics.density).toInt()
            val insets =
                WindowInsetsCompat
                    .Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(px, 0, 0, 0))
                    .build()
            ViewCompat.dispatchApplyWindowInsets(compose.activity.window.decorView, insets)
        }
        compose.waitForIdle()
        val back = compose.onNodeWithContentDescription("Back").iconStart()
        val intro = compose.onNodeWithText("Switch off the ones you never use", substring = true).getUnclippedBoundsInRoot().left
        val screen = compose.onRoot().getUnclippedBoundsInRoot()
        val shiftedRowsStart = sideBar + (screen.right - screen.left - sideBar - ListWidth) / 2 + 16.dp
        assertEquals(shiftedRowsStart.value, back.value, 0.5f)
        assertEquals(shiftedRowsStart.value, intro.value, 0.5f)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun onAPhoneTheBackArrowKeepsThePageMargin() {
        showOpenIn()
        assertEquals(16f, compose.onNodeWithContentDescription("Back").iconStart().value, 0.5f)
    }
}
