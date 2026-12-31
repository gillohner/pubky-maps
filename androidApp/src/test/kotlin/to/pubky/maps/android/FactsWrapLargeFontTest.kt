package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableSharedFlow
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.offline.regions.RegionActions
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The facts on the route sheet and the offline maps page ("Arrive at 12:03 · 3 min · 820 m",
 * "Germany · 0.1 MB · October 2026") wrap at 200 % font on split screens and phones; a wrapped line
 * ends with the dot after its fact, and no line starts with it as a list mark would. Native graphics, so
 * text is measured with real fonts.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h2200dp-notnight-mdpi")
class FactsWrapLargeFontTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var width by mutableIntStateOf(280)

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme { Box(Modifier.width(width.dp)) { content() } }
            }
        }
        compose.waitForIdle()
    }

    /**
     * From a 200 dp split screen to a 412 dp phone in 2 dp steps, so a line is surely cut right
     * before a dot somewhere: no line starts with it. Returns how many texts wrapped at any width.
     */
    private fun assertNoLineStartsWithTheDotAtAnyWidth(): Int {
        var wrapped = 0
        for (w in 200..412 step 2) {
            compose.runOnUiThread { width = w }
            compose.waitForIdle()
            wrapped += assertNoLineStartsWithTheDot(w)
        }
        return wrapped
    }

    /**
     * Every shown text with a dot between facts: none of its lines after the first starts with the
     * dot. Returns how many of those texts wrapped, so a test can check it measured a wrap at all.
     */
    private fun assertNoLineStartsWithTheDot(w: Int): Int {
        val texts =
            SemanticsMatcher("has a dot between facts") { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().any {
                    "· " in
                        it.text
                }
            }
        var wrapped = 0
        for (node in compose.onAllNodes(texts, useUnmergedTree = true).fetchSemanticsNodes()) {
            val results = mutableListOf<TextLayoutResult>()
            node.config
                .getOrNull(SemanticsActions.GetTextLayoutResult)
                ?.action
                ?.invoke(results) ?: continue
            val layout = results.singleOrNull() ?: continue
            val text = layout.layoutInput.text.text
            if (layout.lineCount > 1) wrapped++
            for (line in 1 until layout.lineCount) {
                val start = text.substring(layout.getLineStart(line), layout.getLineEnd(line))
                // One word that fills a line alone ("connection") cannot take its dot along: the
                // break at the no-break space is then forced, as any break inside a word is.
                val before = text.substring(layout.getLineStart(line - 1), layout.getLineEnd(line - 1)).trim('\u00A0', ' ')
                val atNoBreakSpace = start.startsWith('\u00A0') || text.getOrNull(layout.getLineStart(line) - 1) == '\u00A0'
                if (atNoBreakSpace && ' ' !in before) continue
                assertTrue("at $w dp line ${line + 1} of '$text' starts with the dot: '$start'", !start.trimStart().startsWith("·"))
            }
        }
        return wrapped
    }

    @Test
    fun theRouteSheetsFactsNeverStartALineWithTheDot() {
        val directions =
            RouteFixtures
                .directions(status = RouteFixtures.multiStopFound, stops = listOf(RouteFixtures.stop1, RouteFixtures.stop2))
                .copy(
                    vehicle =
                        VehicleProfile(
                            heightMeters = 3.2,
                            widthMeters = 2.3,
                            lengthMeters = 7.4,
                            weightTonnes = 3.5,
                            avoidTolls = true,
                        ),
                )
        show { RouteScreen(RouteFixtures.ui(directions, arrival = "12:09", legArrivals = listOf("12:03", "12:07", "12:09"))) }
        val wrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        assertTrue("the stops' arrivals and the vehicle line wrap at 200 % ($wrapped wrapped)", wrapped >= 100)
    }

    @Test
    fun theOfflineMapsPagesFactsNeverStartALineWithTheDot() {
        val none = {}
        show {
            OfflineMapsScreen(
                OfflineMapsState.Ready(emptyList()),
                onDownloadArea = none,
                onResume = {},
                onDelete = {},
                onBack = none,
                onPause = {},
                onShow = {},
                regions = RegionsUi(RegionFixtures.catalog, RegionFixtures.withChecking, NetworkKind.Unmetered, wifiOnly = true),
                regionActions = RegionActions(),
                messages = MutableSharedFlow(),
            )
        }
        val wrapped = assertNoLineStartsWithTheDotAtAnyWidth()
        assertTrue("the regions' lines wrap at 200 % ($wrapped wrapped)", wrapped >= 100)
    }
}
