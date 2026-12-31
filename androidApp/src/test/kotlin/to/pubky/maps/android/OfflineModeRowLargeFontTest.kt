package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.OFFLINE_MODE_SUMMARY
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The offline sheet's Offline mode row ([to.pubky.maps.map.OfflineModeRow]) puts its switch under
 * the text at the end when the row beside the 40 dp icon and switch is too narrow for the
 * headline or a word of the text (200 % font on a 280 dp split screen), and keeps the switch beside
 * the text otherwise.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
@Config(qualifiers = "w280dp-h640dp-notnight-mdpi")
class OfflineModeRowLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun openOfflineSheet(
        fontScale: Float,
        rtl: Boolean = false,
        onOfflineModeChange: (Boolean) -> Unit = {},
    ) {
        compose.setContent {
            val density = LocalDensity.current
            val direction = if (rtl) LayoutDirection.Rtl else LayoutDirection.Ltr
            var offline by remember { mutableStateOf(true) }
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = fontScale),
                LocalLayoutDirection provides direction,
            ) {
                PubkyMapsTheme {
                    PlaceholderMap(
                        attribution = ServerDefaults.regionsAttribution,
                        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers = MapLayersUi(MapLayerChoice.atStart(usable = false)),
                        controls = MapControlsUi(connected = offline),
                        regions =
                            MapRegionsUi(
                                offlineMode = offline,
                                notice = RegionNotice.Download("zurich", "Zürich", 180_000_000),
                                onOfflineModeChange = { next ->
                                    offline = next
                                    onOfflineModeChange(next)
                                },
                            ),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Offline mode is on").performClick()
        compose.waitForIdle()
    }

    private fun textLayout(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose
            .onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return results.single()
    }

    private fun assertWordsWhole(text: String) {
        val layout = textLayout(text)
        assertFalse("$text overflowed", layout.didOverflowHeight)
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            val atSpace = text[end - 1].isWhitespace() || (end < text.length && text[end].isWhitespace())
            assertTrue(
                "\"$text\" broke mid-word after \"${text.substring(0, end)}\" (${layout.lineCount} lines)",
                atSpace,
            )
        }
    }

    @Test
    fun splitScreenLargeFontPutsSwitchUnderTextAndKeepsWordsWhole() {
        val changes = mutableListOf<Boolean>()
        openOfflineSheet(fontScale = 2f, onOfflineModeChange = changes::add)
        captureScreenRoboImage("screenshots/map-offline-sheet-large-font-splitphone-light.png")

        assertWordsWhole("Offline mode")
        assertEquals(1, textLayout("Offline mode").lineCount)
        assertWordsWhole(OFFLINE_MODE_SUMMARY)
        compose.onNodeWithText("Offline maps").assertIsDisplayed()
        val row = compose.onNodeWithText("Offline mode")
        val rowBounds = row.getUnclippedBoundsInRoot()
        val summaryBounds = compose.onNodeWithText(OFFLINE_MODE_SUMMARY, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the switch (at least 32 dp tall) sits under the summary: row $rowBounds, summary $summaryBounds",
            rowBounds.bottom - summaryBounds.bottom >= 32.dp,
        )
        assertTrue(
            "the summary uses the width freed from the 52 dp switch: row $rowBounds, summary $summaryBounds",
            rowBounds.right - summaryBounds.right < 52.dp,
        )

        assertEquals(ToggleableState.On, row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState))
        row.performClick()
        compose.waitForIdle()
        assertEquals(listOf(false), changes)
        assertEquals(ToggleableState.Off, row.fetchSemanticsNode().config.getOrNull(SemanticsProperties.ToggleableState))
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp-night-mdpi")
    fun splitScreenLargeFontDarkCapturesSheet() {
        openOfflineSheet(fontScale = 2f)
        captureScreenRoboImage("screenshots/map-offline-sheet-large-font-splitphone-dark.png")
        compose.onNodeWithText("Offline maps").assertIsDisplayed()
        val rowBounds = compose.onNodeWithText("Offline mode").getUnclippedBoundsInRoot()
        val summaryBounds = compose.onNodeWithText(OFFLINE_MODE_SUMMARY, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the switch sits under the summary in dark mode: row $rowBounds, summary $summaryBounds",
            rowBounds.bottom - summaryBounds.bottom >= 32.dp,
        )
    }

    @Test
    fun splitScreenLargeFontRtlMirrorsStackedSwitch() {
        openOfflineSheet(fontScale = 2f, rtl = true)
        assertWordsWhole("Offline mode")
        assertEquals(1, textLayout("Offline mode").lineCount)
        assertWordsWhole(OFFLINE_MODE_SUMMARY)
        val rowBounds = compose.onNodeWithText("Offline mode").getUnclippedBoundsInRoot()
        val summaryBounds = compose.onNodeWithText(OFFLINE_MODE_SUMMARY, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the switch sits under the summary in RTL: row $rowBounds, summary $summaryBounds",
            rowBounds.bottom - summaryBounds.bottom >= 32.dp,
        )
        assertTrue(
            "the summary reaches the end (left in RTL) without the 52 dp switch column: row $rowBounds, summary $summaryBounds",
            summaryBounds.left - rowBounds.left < 52.dp,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
    fun phoneLargeFontKeepsSwitchBesideText() {
        openOfflineSheet(fontScale = 2f)
        val rowBounds = compose.onNodeWithText("Offline mode").getUnclippedBoundsInRoot()
        val summaryBounds = compose.onNodeWithText(OFFLINE_MODE_SUMMARY, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the switch (52 dp wide) stays beside the text on 412 dp: row $rowBounds, summary $summaryBounds",
            rowBounds.right - summaryBounds.right >= 52.dp,
        )
        assertTrue("no extra row under the summary on 412 dp", rowBounds.bottom - summaryBounds.bottom < 20.dp)
    }

    @Test
    fun splitScreenNormalFontKeepsSwitchBesideText() {
        openOfflineSheet(fontScale = 1f)
        val rowBounds = compose.onNodeWithText("Offline mode").getUnclippedBoundsInRoot()
        val summaryBounds = compose.onNodeWithText(OFFLINE_MODE_SUMMARY, useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "the switch (52 dp wide) stays beside the text at 100 % font: row $rowBounds, summary $summaryBounds",
            rowBounds.right - summaryBounds.right >= 52.dp,
        )
        assertTrue("no extra row under the summary at 100 % font", rowBounds.bottom - summaryBounds.bottom < 20.dp)
    }
}
