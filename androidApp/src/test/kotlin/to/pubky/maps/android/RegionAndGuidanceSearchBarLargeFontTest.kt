package to.pubky.maps.android

import android.graphics.Color
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.Density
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
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
import to.pubky.maps.offline.regions.CatalogState
import to.pubky.maps.offline.regions.ManifestRegion
import to.pubky.maps.offline.regions.RegionActions
import to.pubky.maps.offline.regions.RegionFile
import to.pubky.maps.offline.regions.RegionFileKind
import to.pubky.maps.offline.regions.RegionManifest
import to.pubky.maps.offline.regions.RegionTree
import to.pubky.maps.offline.regions.RegionsState
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.offline.regions.WorldPack
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.time.Instant

/**
 * At Android's largest font size (200 %) on phones and narrow split screens, empty-state search
 * hints wrap cleanly in Offline maps (`"Search regions"`) and along-route guidance search
 * (`"Search or speak along route"`), the focused cursor stays aligned with line 1 rather than
 * centred across wrapped lines, tapping wrapped lines focuses the input, typing replaces the
 * multi-line hint without breaking single-line sizing, and normal-font bars keep their height.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class RegionAndGuidanceSearchBarLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun sampleRegionsUi(): RegionsUi {
        val file = RegionFile("https://packs.example/bih.pmtiles", 42_000_000, "00".repeat(32))
        val bounds = AreaBounds(15.7, 42.5, 19.6, 45.3)
        val manifest =
            RegionManifest(
                built = Instant.parse("2026-12-13T18:56:05Z"),
                schema = "shortbread@1.1",
                mapData = Instant.parse("2026-10-19T00:00:04Z"),
                boundaries = file,
                world = WorldPack(6, mapOf(RegionFileKind.Tiles to file)),
                regions =
                    listOf(
                        ManifestRegion("europe", "Europe", null, bounds),
                        ManifestRegion("bih", "Bosnia and Herzegovina", "europe", bounds),
                        ManifestRegion("bih-sarajevo", "Sarajevo", "bih", bounds, mapOf(RegionFileKind.Tiles to file)),
                    ),
            )
        return RegionsUi(
            catalog = CatalogState(loaded = true, tree = RegionTree(manifest)),
            phone = RegionsState(loaded = true),
            network = NetworkKind.Unmetered,
            wifiOnly = true,
        )
    }

    @Test
    @Config(qualifiers = "w240dp-h640dp")
    fun regionSearchHintWrapsToTwoLinesInsteadOfClippingOnNarrowSplitPhoneAtLargeFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OfflineMapsScreen(
                        state = OfflineMapsState.Ready(emptyList()),
                        onDownloadArea = {},
                        onResume = {},
                        onDelete = {},
                        onBack = {},
                        regions = sampleRegionsUi(),
                        regionActions = RegionActions(),
                    )
                }
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Search regions").performClick()
        compose.waitForIdle()
        // TalkBack reads only the field's contentDescription, not the decorative hint.
        assertTrue(compose.onAllNodesWithText("Search regions", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        val fieldNode = compose.onNodeWithContentDescription("Search regions by name")
        val emptyBounds = fieldNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected wrapped 'Search regions' hint taller than 60 dp on 240 dp 2x, got $emptyBounds",
            (emptyBounds.bottom - emptyBounds.top) > 60.dp,
        )
        // Tapping the bottom line of the wrapped hint focuses the field, and typing shrinks back to 1 line.
        compose.onRoot().performTouchInput {
            click(
                Offset(
                    fieldNode
                        .fetchSemanticsNode()
                        .boundsInRoot.center.x,
                    fieldNode.fetchSemanticsNode().boundsInRoot.bottom - 4f,
                ),
            )
        }
        compose.waitForIdle()
        assertTrue(fieldNode.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false })
        fieldNode.performTextInput("Bayern")
        compose.waitForIdle()
        val typedBounds = fieldNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected single-line typed height (~48 dp) < wrapped hint height ($emptyBounds), got $typedBounds",
            (typedBounds.bottom - typedBounds.top) < (emptyBounds.bottom - emptyBounds.top) - 12.dp,
        )
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun guidanceSearchBarWrapsHintAlignsCursorOnLineOneAndTappingLowerLineFocusesField() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme(darkTheme = false) {
                    PlaceholderMap(
                        guidance =
                            GuidanceFixtures.ui(
                                alongRouteSearch =
                                    GuidanceSearchUi(
                                        state = AlongRouteState(open = true),
                                        onClose = {},
                                        onBackToTiles = {},
                                        onPickTile = {},
                                        onSubmitQuery = {},
                                        onPickPlace = {},
                                        onVoiceSearch = {},
                                    ),
                            ),
                    )
                }
            }
        }
        compose.waitForIdle()
        assertTrue(compose.onAllNodesWithText("Search or speak along route", useUnmergedTree = true).fetchSemanticsNodes().isEmpty())
        val fieldNode = compose.onNodeWithContentDescription("Search or speak along route")
        val emptyBounds = fieldNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected wrapped guidance hint taller than 60 dp at 2x, got $emptyBounds",
            (emptyBounds.bottom - emptyBounds.top) > 60.dp,
        )
        // Tapping the lower half of the wrapped hint focuses the field and draws the cursor on line 1.
        compose.onRoot().performTouchInput {
            click(
                Offset(
                    fieldNode
                        .fetchSemanticsNode()
                        .boundsInRoot.center.x,
                    fieldNode.fetchSemanticsNode().boundsInRoot.bottom - 4f,
                ),
            )
        }
        compose.waitForIdle()
        assertTrue(fieldNode.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false })

        val bitmap = fieldNode.captureToImage().asAndroidBitmap()
        val cursorRows =
            (0 until bitmap.height).filter { y ->
                (0 until bitmap.width).any { x ->
                    val pixel = bitmap.getPixel(x, y)
                    Color.green(pixel) - Color.red(pixel) > 40 && Color.blue(pixel) - Color.red(pixel) > 30
                }
            }
        assertTrue("Expected focused teal cursor in field bitmap (${bitmap.width}x${bitmap.height})", cursorRows.isNotEmpty())
        assertTrue(
            "Expected cursor aligned with line 1 (top half of ${bitmap.height}px), got rows ${cursorRows.first()}..${cursorRows.last()}",
            cursorRows.first() < bitmap.height / 5 && cursorRows.last() <= bitmap.height / 2 + 4,
        )

        fieldNode.performTextInput("coffee")
        compose.waitForIdle()
        val typedBounds = fieldNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected single-line typed height < wrapped hint height ($emptyBounds), got $typedBounds",
            (typedBounds.bottom - typedBounds.top) < (emptyBounds.bottom - emptyBounds.top) - 12.dp,
        )
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp")
    fun guidanceSearchBarGrowsForAllFourWrappedLinesInRtlAtLargeFontOnSplitPhone() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    PlaceholderMap(
                        guidance =
                            GuidanceFixtures.ui(
                                alongRouteSearch =
                                    GuidanceSearchUi(
                                        state = AlongRouteState(open = true),
                                        onClose = {},
                                        onBackToTiles = {},
                                        onPickTile = {},
                                        onSubmitQuery = {},
                                        onPickPlace = {},
                                        onVoiceSearch = {},
                                    ),
                            ),
                    )
                }
            }
        }
        compose.waitForIdle()
        val fieldBounds = compose.onNodeWithContentDescription("Search or speak along route").getUnclippedBoundsInRoot()
        assertTrue(
            "Expected 4 wrapped lines (> 120 dp) on 280 dp 2x RTL, got $fieldBounds",
            (fieldBounds.bottom - fieldBounds.top) > 120.dp,
        )
    }

    @Test
    fun regionSearchFieldKeepsStandardHeightAtNormalFont() {
        compose.setContent {
            PubkyMapsTheme {
                OfflineMapsScreen(
                    state = OfflineMapsState.Ready(emptyList()),
                    onDownloadArea = {},
                    onResume = {},
                    onDelete = {},
                    onBack = {},
                    regions = sampleRegionsUi(),
                    regionActions = RegionActions(),
                )
            }
        }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Search regions").performClick()
        compose.waitForIdle()
        val fieldBounds = compose.onNodeWithContentDescription("Search regions by name").getUnclippedBoundsInRoot()
        assertEquals(48f, (fieldBounds.bottom - fieldBounds.top).value, 0.5f)
    }
}
