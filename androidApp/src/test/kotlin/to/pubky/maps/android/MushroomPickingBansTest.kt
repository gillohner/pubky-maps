package to.pubky.maps.android

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import androidx.compose.ui.text.TextLayoutResult
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.AppSettings
import to.pubky.maps.place.FORAGING_RULE_SOURCES
import to.pubky.maps.settings.MushroomPickingBansScreen
import to.pubky.maps.ui.PubkyMapsTheme

private const val PHONE = "w412dp-h915dp"
private const val TABLET = "w1280dp-h800dp"

/**
 * Settings → Local rules → Mushroom picking bans: switch behaviour, covered regions with sources
 * and check dates, no-rule-shown disclaimer, and large-font wrapping.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class MushroomPickingBansTest {
    @get:Rule
    val compose = createComposeRule()

    private var settings by mutableStateOf(AppSettings())
    private var backs = 0

    private fun show(dark: Boolean = false) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = dark) {
                MushroomPickingBansScreen(
                    settings = settings,
                    onMushroomPickingBansChange = { on -> settings = settings.copy(mushroomPickingBans = on) },
                    onBack = { backs++ },
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun switchExplainsRulesDisclaimerSourcesAndToggles() {
        show()
        assertEquals(2, compose.onAllNodesWithText("Mushroom picking bans").fetchSemanticsNodes().size)
        compose
            .onNodeWithText("On days when picking is banned, mark the area closed and turn off sharing finds. Off: only show the rule.")
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Switch))
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.On))
        compose.onNodeWithText("No rule shown here does not mean picking is allowed.", substring = true).assertIsDisplayed()

        compose.onNodeWithText("On days when picking is banned", substring = true).performClick()
        assertFalse(settings.mushroomPickingBans)
        compose
            .onNodeWithText("On days when picking is banned", substring = true)
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.ToggleableState, ToggleableState.Off))

        val list = compose.onNode(hasScrollAction())
        for (entry in FORAGING_RULE_SOURCES) {
            list.performScrollToNode(hasText(entry.region))
            compose
                .onNode(
                    hasText(entry.region) and
                        hasText("Source: ${entry.source} · Checked ${entry.checkedDate}", substring = true),
                ).assertIsDisplayed()
        }

        compose.onNodeWithContentDescription("Back").performClick()
        assertEquals(1, backs)
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun largeFontWrapsEveryTextWithoutTruncation() {
        RuntimeEnvironment.setFontScale(2f)
        show()
        val texts =
            compose
                .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .fetchSemanticsNodes()
        assertTrue("only ${texts.size} texts on the page", texts.size >= 5)
        for (node in texts) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            val text = layout.layoutInput.text
            assertFalse("\"$text\" overflows vertically", layout.didOverflowHeight)
            for (line in 0 until layout.lineCount) {
                assertFalse("\"$text\" is ellipsized at line $line", layout.isLineEllipsized(line))
            }
        }
        assertEquals(1, compose.onAllNodesWithText("Countries and cantons with rules").fetchSemanticsNodes().size)
        captureScreenRoboImage("screenshots/settings-mushroom-picking-bans-large-font-phone-light.png")
    }

    @Test
    @Config(qualifiers = "$PHONE-notnight-mdpi")
    fun phoneLight() {
        show(dark = false)
        captureScreenRoboImage("screenshots/settings-mushroom-picking-bans-phone-light.png")
    }

    @Test
    @Config(qualifiers = "$PHONE-night-mdpi")
    fun phoneDark() {
        show(dark = true)
        captureScreenRoboImage("screenshots/settings-mushroom-picking-bans-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "$TABLET-notnight-mdpi")
    fun tabletLight() {
        show(dark = false)
        captureScreenRoboImage("screenshots/settings-mushroom-picking-bans-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "$TABLET-night-mdpi")
    fun tabletDark() {
        show(dark = true)
        captureScreenRoboImage("screenshots/settings-mushroom-picking-bans-tablet-dark.png")
    }
}
