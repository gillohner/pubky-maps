package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasScrollToNodeAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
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
import to.pubky.maps.AppInfo
import to.pubky.maps.config.AppSettings
import to.pubky.maps.settings.ExperimentalScreen
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.update.UpdateChannel
import to.pubky.maps.update.UpdateStatus
import to.pubky.maps.update.UpdatesUiState

/**
 * A list row (`ListRow`: Settings and its pages) keeps every word whole: at 200 % font on a 280 dp
 * split screen a word that does not fit beside the icon and the chevron or switch moves the chevron
 * or switch under the text, at the end; at the normal font it stays beside the text.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w280dp-h915dp-notnight-mdpi")
class ListRowLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private val experimentalSummary = "Features still being tried out"
    private val typedPosts = "Typed posts (experimental)"

    private fun show(
        fontScale: Float,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme { content() }
            }
        }
        compose.waitForIdle()
    }

    @Composable
    private fun Settings() =
        SettingsScreen(
            appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
            settings = AppSettings(),
            onOpenServers = {},
            onOpenStoredOnline = {},
            onOpenOpenIn = {},
            onThemeChange = {},
            onOpenLicences = {},
            onBack = {},
            updates =
                UpdatesUiState(
                    channel = UpdateChannel.Edge,
                    autoCheck = true,
                    status = UpdateStatus.UpToDate("0.1.0-edge.11"),
                    dialog = null,
                ),
            recentSearchCount = 12,
            offlineMaps = "2 areas on this phone",
        )

    /** Every text on screen breaks its lines only at spaces and hyphens. */
    private fun assertEveryWordWhole() {
        val nodes = compose.onAllNodes(SemanticsMatcher("any") { true }, useUnmergedTree = true).fetchSemanticsNodes()
        for (node in nodes) {
            val action = node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action ?: continue
            val results = mutableListOf<TextLayoutResult>()
            action(results)
            val layout = results.firstOrNull() ?: continue
            val text = layout.layoutInput.text.text
            for (line in 0 until layout.lineCount - 1) {
                val end = layout.getLineEnd(line)
                val atBreak = text[end - 1].isWhitespace() || text[end - 1] == '-' || (end < text.length && text[end].isWhitespace())
                assertTrue("\"$text\" broke mid-word after \"${text.substring(0, end)}\"", atBreak)
            }
        }
    }

    @Test
    fun settingsRowsKeepEveryWordWholeAndPutTheChevronUnderAtLargeFontOnSplitScreen() {
        show(fontScale = 2f) { Settings() }
        assertEveryWordWhole()
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Experimental"))
        compose.waitForIdle()
        val row = compose.onNodeWithText("Experimental")
        compose.onRoot().captureRoboImage("screenshots/settings-experimental-large-font-splitphone-light.png")

        assertEveryWordWhole()
        val rowBounds = row.getUnclippedBoundsInRoot()
        val summaryBounds = compose.onNodeWithText(experimentalSummary, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the chevron (24 dp) sits under the summary: row $rowBounds, summary $summaryBounds",
            rowBounds.bottom - summaryBounds.bottom >= 24.dp,
        )
    }

    @Test
    fun experimentalSwitchKeepsItsTitleWholeAndToggles() {
        var on by mutableStateOf(false)
        show(fontScale = 2f) {
            var typed by remember { mutableStateOf(false) }
            ExperimentalScreen(
                settings = AppSettings().copy(typedPosts = typed),
                grant = TypedPostsGrant.NotAllowed,
                onTypedPostsChange = {
                    typed = it
                    on = it
                },
                onOpenService = {},
                onSignInAgain = {},
                onBack = {},
            )
        }
        compose.onRoot().captureRoboImage("screenshots/experimental-large-font-splitphone-light.png")

        assertEveryWordWhole()
        val row = compose.onNodeWithText(typedPosts)
        val rowBounds = row.getUnclippedBoundsInRoot()
        val titleBounds = compose.onNodeWithText(typedPosts, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the switch sits under the title, not beside it: row $rowBounds, title $titleBounds",
            rowBounds.right - titleBounds.right < 52.dp,
        )

        assertEquals(ToggleableState.Off, row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState))
        row.performClick()
        compose.waitForIdle()
        assertTrue(on)
        assertEquals(ToggleableState.On, row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState))
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun theChevronStaysBesideTheTextAtNormalFont() {
        show(fontScale = 1f) { Settings() }
        compose.onNode(hasScrollToNodeAction()).performScrollToNode(hasText("Experimental"))
        compose.waitForIdle()
        val row = compose.onNodeWithText("Experimental")

        val rowBounds = row.getUnclippedBoundsInRoot()
        val summaryBounds = compose.onNodeWithText(experimentalSummary, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the chevron (24 dp) sits beside the summary: row $rowBounds, summary $summaryBounds",
            rowBounds.right - summaryBounds.right >= 24.dp,
        )
        assertTrue("no line under the text for the chevron", rowBounds.bottom - summaryBounds.bottom < 16.dp)
    }
}
