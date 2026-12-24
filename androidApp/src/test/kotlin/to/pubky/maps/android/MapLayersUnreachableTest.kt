package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Density
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * The Layers panel's unreachable notice ([to.pubky.maps.map.MapLayersPanel]): "Try again" sits
 * beside the error text when both fit on one line, and under it at the end when the text wraps
 * (several layers or 200 % font) so the text keeps the panel's full width.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapLayersUnreachableTest {
    @get:Rule
    val compose = createComposeRule()

    private var retries = 0

    private fun showLayers(
        unreachable: List<String>,
        fontScale: Float = 1f,
        dark: Boolean = false,
    ) {
        retries = 0
        compose.setContent {
            PubkyMapsTheme(darkTheme = dark) {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = dark)
                                .first()
                                .attribution,
                        mapUnavailable = false,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenSettings = {},
                        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers =
                            MapLayersUi(
                                choice =
                                    MapLayerChoice(
                                        type = MapType.Terrain,
                                        details = setOf(MapDetail.PubkyPlaces, MapDetail.StreetPhotos, MapDetail.Hiking),
                                        usable = true,
                                    ),
                                unreachable = unreachable,
                                onRetry = { retries++ },
                            ),
                    ) {
                        Box(Modifier.fillMaxSize().background(placeholderMapColor(dark = dark)), contentAlignment = Alignment.Center) {
                            Text("Map", color = Color(0xFF9A968E))
                        }
                    }
                }
            }
        }
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
    }

    @Test
    fun singleShortLayerKeepsTryAgainBesideTheTextAtNormalFont() {
        showLayers(unreachable = listOf("the hiking layer"), fontScale = 1f)
        val note = compose.onNodeWithText("Can't reach the hiking layer").assertIsDisplayed().getUnclippedBoundsInRoot()
        val retry = compose.onNodeWithText("Try again").assertIsDisplayed().getUnclippedBoundsInRoot()
        assertTrue("Try again ($retry) should sit beside the note ($note)", retry.left >= note.right)
    }

    @Test
    fun multipleLayersStackTryAgainUnderFullWidthTextOnPhone() {
        showLayers(unreachable = listOf("the terrain map", "street-level photos", "the hiking layer"), fontScale = 1f)
        val retry =
            compose
                .onNodeWithText("Try again")
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val noteNode =
            compose
                .onNodeWithText("Can't reach the terrain map, street-level photos and the hiking layer")
                .assertIsDisplayed()
        noteNode.assert(SemanticsMatcher.expectValue(SemanticsProperties.LiveRegion, LiveRegionMode.Polite))
        val note = noteNode.getUnclippedBoundsInRoot()
        assertTrue("Try again ($retry) should sit under the note ($note)", retry.top >= note.bottom)
        assertTrue("Note ($note) should use full width over Try again ($retry)", note.right > retry.left)
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, retries)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun multipleLayersStackTryAgainUnderFullWidthTextInDarkMode() {
        showLayers(unreachable = listOf("the terrain map", "street-level photos", "the hiking layer"), fontScale = 1f, dark = true)
        val retry =
            compose
                .onNodeWithText("Try again")
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val note =
            compose
                .onNodeWithText("Can't reach the terrain map, street-level photos and the hiking layer")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Try again ($retry) should sit under the note ($note) in dark mode", retry.top >= note.bottom)
        assertTrue("Note ($note) should use full width over Try again ($retry) in dark mode", note.right > retry.left)
    }

    @Test
    fun largestFontStacksTryAgainUnderFullWidthTextEvenForOneLayer() {
        showLayers(unreachable = listOf("the hiking layer"), fontScale = 2f)
        val retry =
            compose
                .onNodeWithText("Try again")
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val note =
            compose
                .onNodeWithText("Can't reach the hiking layer")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Try again ($retry) should sit under the note ($note) at 200% font", retry.top >= note.bottom)
        assertTrue("Note ($note) should use full width over Try again ($retry) at 200% font", note.right > retry.left)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun multipleLayersKeepTryAgainBesideTheTextInWideSheet() {
        showLayers(unreachable = listOf("the terrain map", "street-level photos", "the hiking layer"), fontScale = 1f)
        val retry =
            compose
                .onNodeWithText("Try again")
                .performScrollTo()
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        val note =
            compose
                .onNodeWithText("Can't reach the terrain map, street-level photos and the hiking layer")
                .assertIsDisplayed()
                .getUnclippedBoundsInRoot()
        assertTrue("Try again ($retry) should sit beside the note ($note) on tablet", retry.left >= note.right)
    }
}
