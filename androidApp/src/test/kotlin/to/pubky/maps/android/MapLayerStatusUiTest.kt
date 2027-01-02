package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isToggleable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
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
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.MapDetailStatus
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapNotice
import to.pubky.maps.map.MapSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * UI and screenshot tests for active layer status labels on the Layers panel tiles and the single
 * map notice chip for the layer switched on last.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
@OptIn(ExperimentalRoborazziApi::class)
class MapLayerStatusUiTest {
    @get:Rule
    val compose = createComposeRule()

    private var details by mutableStateOf(
        setOf(
            MapDetail.PubkyPlaces,
            MapDetail.Bookmarks,
            MapDetail.Hiking,
            MapDetail.Wheelchair,
            MapDetail.Vegan,
            MapDetail.Bitcoin,
        ),
    )
    private var usable by mutableStateOf(true)
    private var hasEmissionClass by mutableStateOf(false)
    private var statuses by mutableStateOf<Map<MapDetail, MapDetailStatus>>(emptyMap())
    private var layerNotice by mutableStateOf<MapNotice.LayerStatus?>(null)
    private var tappedNotices = mutableListOf<MapNotice.LayerStatus>()
    private var dismissedNotices = mutableListOf<MapNotice.LayerStatus>()

    private fun show(
        dark: Boolean = false,
        fontScale: Float = 1f,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = fontScale)) {
                PubkyMapsTheme(darkTheme = dark) {
                    PlaceholderMap(
                        search = MapSearch(SearchState(), recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers =
                            MapLayersUi(
                                choice = MapLayerChoice(MapType.Default, details, usable),
                                statuses = statuses,
                                hasEmissionClass = hasEmissionClass,
                            ),
                        layerNotice = layerNotice,
                        onTapLayerNotice = { tappedNotices += it },
                        onDismissLayerNotice = { dismissedNotices += it },
                    )
                }
            }
        }
        compose.waitForIdle()
    }

    private val inPanel = hasAnyAncestor(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, "Map layers"))

    @Test
    fun panelTilesShowStatusLabelsAndTalkBackStateDescriptions() {
        statuses =
            mapOf(
                MapDetail.Wheelchair to MapDetailStatus.TooFarOut(16.0),
                MapDetail.Vegan to MapDetailStatus.Loading,
                MapDetail.Bitcoin to MapDetailStatus.Empty(GeoPoint(47.37, 8.54)),
                MapDetail.Hiking to MapDetailStatus.Unreachable,
            )
        show()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()

        compose
            .onNode(isToggleable() and hasText("Wheelchair access"))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On, zoom in to see wheelchair access"))
            .assert(
                SemanticsMatcher("does not duplicate status in merged text") { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.map { it.text } == listOf("Wheelchair access")
                },
            )
        compose
            .onNode(isToggleable() and hasText("Vegan"))
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On, loading vegan places"))
        compose
            .onNode(isToggleable() and hasText("Bitcoin"))
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On, no bitcoin places here"))
        compose
            .onNode(isToggleable() and hasText("Hiking"))
            .performScrollTo()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On, can't reach map layers"))
        captureScreenRoboImage("screenshots/map-layers-status-phone-light.png")
    }

    @Test
    @Config(qualifiers = "+night")
    fun panelTilesStatusPhoneDark() {
        statuses =
            mapOf(
                MapDetail.Wheelchair to MapDetailStatus.TooFarOut(16.0),
                MapDetail.Vegan to MapDetailStatus.Loading,
                MapDetail.Bitcoin to MapDetailStatus.Empty(GeoPoint(47.37, 8.54)),
                MapDetail.Hiking to MapDetailStatus.Unreachable,
            )
        show(dark = true)
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose.onNode(isToggleable() and hasText("Wheelchair access")).performScrollTo().assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-layers-status-phone-dark.png")
    }

    @Test
    fun panelTilesStatusLargeFontKeepsEveryLabelWhole() {
        statuses =
            mapOf(
                MapDetail.Wheelchair to MapDetailStatus.TooFarOut(16.0),
                MapDetail.Vegan to MapDetailStatus.Loading,
                MapDetail.Bitcoin to MapDetailStatus.Empty(),
                MapDetail.Hiking to MapDetailStatus.Unreachable,
            )
        show(fontScale = 2f)
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose.onNode(isToggleable() and hasText("Wheelchair access")).performScrollTo().assertIsDisplayed()
        val texts =
            compose
                .onAllNodes(inPanel and SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult), useUnmergedTree = true)
                .fetchSemanticsNodes()
        for (node in texts) {
            val layouts = mutableListOf<TextLayoutResult>()
            node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
            val layout = layouts.single()
            val text = layout.layoutInput.text
            assertFalse("\"$text\" overflowed height", layout.didOverflowHeight)
            for (line in 0 until layout.lineCount) {
                assertFalse("\"$text\" ellipsized", layout.isLineEllipsized(line))
                val width = layout.getLineRight(line) - layout.getLineLeft(line)
                assertTrue("\"$text\" line $line wider than box", width <= layout.size.width + 1f)
            }
        }
        captureScreenRoboImage("screenshots/map-layers-status-large-font-phone-light.png")
    }

    @Test
    fun everyMapDetailStatusRendersInPanel() {
        hasEmissionClass = true
        show()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        for (detail in MapDetail.entries.filter { it.inLayersPanel }) {
            details = setOf(detail)
            usable = true
            statuses = mapOf(detail to MapDetailStatus.TooFarOut(16.0))
            compose.waitForIdle()
            compose.onNode(isToggleable() and hasText(detail.title)).performScrollTo().assertIsDisplayed()
            compose
                .onNode(isToggleable() and hasText(detail.title))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))

            statuses = mapOf(detail to MapDetailStatus.Loading)
            compose.waitForIdle()
            compose
                .onNode(isToggleable() and hasText(detail.title))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))

            statuses = mapOf(detail to MapDetailStatus.Empty())
            compose.waitForIdle()
            compose
                .onNode(isToggleable() and hasText(detail.title))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))

            statuses = mapOf(detail to MapDetailStatus.Unreachable)
            compose.waitForIdle()
            compose
                .onNode(isToggleable() and hasText(detail.title))
                .assert(SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription))

            usable = false
            statuses = mapOf(detail to if (detail.needsConnection) MapDetailStatus.Offline else MapDetailStatus.NeedsConnection)
            compose.waitForIdle()
            if (detail.needsConnection) {
                compose.onNode(isToggleable() and hasText(detail.title)).assertIsNotEnabled()
            } else {
                val spokenTitle =
                    if (detail == MapDetail.Bitcoin || detail == MapDetail.PubkyPlaces) {
                        detail.title
                    } else {
                        detail.title.replaceFirstChar(Char::lowercaseChar)
                    }
                val expectedSuffix =
                    if (detail == MapDetail.Bitcoin) "needs a connection once" else "needs a connection"
                compose
                    .onNode(isToggleable() and hasText(detail.title))
                    .assert(
                        SemanticsMatcher.expectValue(
                            SemanticsProperties.StateDescription,
                            "On, $spokenTitle $expectedSuffix",
                        ),
                    )
            }
        }
    }

    @Test
    fun mapNoticeChipSupportsZoomNearestLoadingAndDismiss() {
        val zoomNotice = MapNotice.LayerStatus(MapDetail.Wheelchair, MapDetailStatus.TooFarOut(16.0))
        layerNotice = zoomNotice
        show()
        compose
            .onNodeWithText("Zoom in to see wheelchair access")
            .assertIsDisplayed()
            .assert(SemanticsMatcher("click label") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Zoom in" })
            .performClick()
        assertEquals(listOf(zoomNotice), tappedNotices)
        captureScreenRoboImage("screenshots/map-notice-layer-zoom-phone-light.png")

        val nearestNotice = MapNotice.LayerStatus(MapDetail.Bitcoin, MapDetailStatus.Empty(GeoPoint(47.37, 8.54)))
        layerNotice = nearestNotice
        compose.waitForIdle()
        compose
            .onNodeWithText("No bitcoin places here")
            .assertIsDisplayed()
            .assert(SemanticsMatcher("click label") { it.config.getOrNull(SemanticsActions.OnClick)?.label == "Go to nearest" })
            .performClick()
        assertEquals(listOf(zoomNotice, nearestNotice), tappedNotices)

        val emptyWithoutNearest = MapNotice.LayerStatus(MapDetail.StreetPhotos, MapDetailStatus.Empty(null))
        layerNotice = emptyWithoutNearest
        compose.waitForIdle()
        compose
            .onNodeWithText("No street view here")
            .assertIsDisplayed()
            .assert(SemanticsMatcher("not clickable") { it.config.getOrNull(SemanticsActions.OnClick) == null })

        val loadingNotice = MapNotice.LayerStatus(MapDetail.Vegan, MapDetailStatus.Loading)
        layerNotice = loadingNotice
        compose.waitForIdle()
        compose
            .onNodeWithText("Loading vegan places")
            .assertIsDisplayed()
            .assert(SemanticsMatcher("not clickable") { it.config.getOrNull(SemanticsActions.OnClick) == null })

        val dismissAction =
            compose
                .onNodeWithText("Loading vegan places")
                .fetchSemanticsNode()
                .config[SemanticsActions.CustomActions]
                .single { it.label == "Dismiss" }
        compose.runOnUiThread { dismissAction.action() }
        compose.waitForIdle()
        assertEquals(listOf(loadingNotice), dismissedNotices)
    }

    @Test
    @Config(qualifiers = "+night")
    fun mapNoticeZoomPhoneDark() {
        layerNotice = MapNotice.LayerStatus(MapDetail.Wheelchair, MapDetailStatus.TooFarOut(16.0))
        show(dark = true)
        compose.onNodeWithText("Zoom in to see wheelchair access").assertIsDisplayed()
        val bounds = compose.onNodeWithText("Zoom in to see wheelchair access").getUnclippedBoundsInRoot()
        assertTrue((bounds.bottom - bounds.top).value > 0f)
        captureScreenRoboImage("screenshots/map-notice-layer-zoom-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun panelTilesStatusTabletLight() {
        statuses =
            mapOf(
                MapDetail.Wheelchair to MapDetailStatus.TooFarOut(16.0),
                MapDetail.Vegan to MapDetailStatus.Loading,
                MapDetail.Bitcoin to MapDetailStatus.Empty(GeoPoint(47.37, 8.54)),
                MapDetail.Hiking to MapDetailStatus.Unreachable,
            )
        show()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose
            .onNode(isToggleable() and hasText("Wheelchair access"))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On, zoom in to see wheelchair access"))
        captureScreenRoboImage("screenshots/map-layers-status-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun panelTilesStatusTabletDark() {
        statuses =
            mapOf(
                MapDetail.Wheelchair to MapDetailStatus.TooFarOut(16.0),
                MapDetail.Vegan to MapDetailStatus.Loading,
                MapDetail.Bitcoin to MapDetailStatus.Empty(GeoPoint(47.37, 8.54)),
                MapDetail.Hiking to MapDetailStatus.Unreachable,
            )
        show(dark = true)
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose
            .onNode(isToggleable() and hasText("Wheelchair access"))
            .performScrollTo()
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, "On, zoom in to see wheelchair access"))
        captureScreenRoboImage("screenshots/map-layers-status-tablet-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun mapNoticeZoomTabletLight() {
        layerNotice = MapNotice.LayerStatus(MapDetail.Wheelchair, MapDetailStatus.TooFarOut(16.0))
        show()
        compose.onNodeWithText("Zoom in to see wheelchair access").assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-notice-layer-zoom-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun mapNoticeZoomTabletDark() {
        layerNotice = MapNotice.LayerStatus(MapDetail.Wheelchair, MapDetailStatus.TooFarOut(16.0))
        show(dark = true)
        compose.onNodeWithText("Zoom in to see wheelchair access").assertIsDisplayed()
        captureScreenRoboImage("screenshots/map-notice-layer-zoom-tablet-dark.png")
    }

    @Test
    fun mapNoticeUnreachableLargeFontPhoneLight() {
        layerNotice = MapNotice.LayerStatus(MapDetail.Wheelchair, MapDetailStatus.Unreachable)
        show(fontScale = 2f)
        val note = compose.onNodeWithText("Can't reach wheelchair access", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val action = compose.onNodeWithText("Try again", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("Try again drops under the wrapped layer notice at 2x", action.top >= note.bottom)
        captureScreenRoboImage("screenshots/map-notice-layer-unreachable-large-font-phone-light.png")
    }
}
