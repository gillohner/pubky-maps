package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.NO_SHARPER_IMAGERY_TEXT
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.Space
import kotlin.math.ceil

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"
private const val SPLIT_PHONE_LIGHT = "w280dp-h915dp-notnight-mdpi"
private const val SPLIT_PHONE_DARK = "w280dp-h915dp-night-mdpi"
private const val TABLET_LIGHT = "w1280dp-h800dp-notnight-mdpi"
private const val TABLET_DARK = "w1280dp-h800dp-night-mdpi"

/**
 * The "No sharper imagery here" pill above the credits chip when Satellite draws only Sentinel-2
 * past zoom 14, captured on phone and tablet in light and dark mode and at 200 % font.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class ImageryNoteTest {
    @get:Rule
    val compose = createComposeRule()

    private val satelliteCredits =
        ServerDefaults.lists
            .mapStyles(darkTheme = false)
            .first()
            .attribution +
            AttributionLink(
                "Sentinel-2 cloudless 2016 by EOX (modified Copernicus Sentinel data 2016 & 2017)",
                "https://s2maps.eu",
            )

    private fun show(
        note: String? = NO_SHARPER_IMAGERY_TEXT,
        fontScale: Float = 1f,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    ) {
        compose.setContent {
            PubkyMapsTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(
                    LocalDensity provides Density(density.density, fontScale),
                    LocalLayoutDirection provides layoutDirection,
                ) {
                    PlaceholderMap(
                        attribution = satelliteCredits,
                        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers = MapLayersUi(MapLayerChoice(MapType.Satellite, MapLayerChoice.DEFAULT_DETAILS, usable = true)),
                        imageryNote = note,
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun phoneLight() {
        show()
        compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-imagery-note-phone-light.png")
    }

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun phoneDark() {
        show()
        compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-imagery-note-phone-dark.png")
    }

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun tabletLight() {
        show()
        compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-imagery-note-tablet-light.png")
    }

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun tabletDark() {
        show()
        compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-imagery-note-tablet-dark.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun largeFontPhoneLight() {
        show(fontScale = 2f)
        compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-imagery-note-large-font-phone-light.png")
    }

    private fun assertNoteHugsLongestLine(expectedWrapped: Boolean = true) {
        val node = compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT)
        node.assertIsDisplayed()
        val bounds = node.getUnclippedBoundsInRoot()
        val results = mutableListOf<TextLayoutResult>()
        node
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        val layout = results.single()
        if (expectedWrapped) {
            assertTrue("expected wrapped imagery note on split screen", layout.lineCount > 1)
        } else {
            assertTrue("expected single-line imagery note at 100 % font", layout.lineCount == 1)
        }
        val longestLinePx = (0 until layout.lineCount).maxOf { ceil(layout.getLineRight(it) - layout.getLineLeft(it)) }
        val expectedWidthPx = longestLinePx + with(compose.density) { Space.sm.roundToPx() * 2 }
        val pillWidthPx = with(compose.density) { (bounds.right - bounds.left).toPx() }
        assertTrue(
            "imagery note pill ($pillWidthPx px) should hug its longest line ($expectedWidthPx px)",
            pillWidthPx in (expectedWidthPx - 4f)..(expectedWidthPx + 4f),
        )
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun normalFontPhoneHugsSingleLine() {
        show(fontScale = 1f)
        assertNoteHugsLongestLine(expectedWrapped = false)
    }

    @Test
    @Config(qualifiers = SPLIT_PHONE_LIGHT)
    fun largeFontSplitPhoneLight() {
        show(fontScale = 2f)
        captureScreenRoboImage("screenshots/map-imagery-note-large-font-splitphone-light.png")
        assertNoteHugsLongestLine()
    }

    @Test
    @Config(qualifiers = SPLIT_PHONE_DARK)
    fun largeFontSplitPhoneDark() {
        show(fontScale = 2f)
        captureScreenRoboImage("screenshots/map-imagery-note-large-font-splitphone-dark.png")
        assertNoteHugsLongestLine()
    }

    @Test
    @Config(qualifiers = SPLIT_PHONE_LIGHT)
    fun largeFontSplitPhoneRtl() {
        show(fontScale = 2f, layoutDirection = LayoutDirection.Rtl)
        assertNoteHugsLongestLine()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun absentWhenNull() {
        show(note = null)
        compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun fadesOutWhenClearedInsteadOfSnapping() {
        var current by mutableStateOf<String?>(NO_SHARPER_IMAGERY_TEXT)
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(
                    attribution = satelliteCredits,
                    search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                    layers = MapLayersUi(MapLayerChoice(MapType.Satellite, MapLayerChoice.DEFAULT_DETAILS, usable = true)),
                    imageryNote = current,
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertIsDisplayed()
        compose.mainClock.autoAdvance = false
        current = null
        compose.mainClock.advanceTimeByFrame()
        // Mid-exit transition: the pill stays composed while fading out instead of snapping away.
        compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertExists()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText(NO_SHARPER_IMAGERY_TEXT).assertDoesNotExist()
    }
}
