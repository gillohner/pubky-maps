package to.pubky.maps.android

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.RegionPageScreen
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
import to.pubky.maps.osm.NotePage
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.settings.ServerListScreen
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import kotlin.time.Instant

private const val PLACE_URI = "https://www.openstreetmap.org/node/270803095"
private const val LONG_COLLECTION = "Coffee in the Altstadt and Niederdorf"

/**
 * At Android's largest font (200 %) on a phone, a [PageBar] wraps long titles instead of cutting
 * them on one line, and keeps 8 dp vertical breathing room around multi-line titles so a write
 * bar's title does not meet the top edge or the content below.
 *
 * Uses native Robolectric graphics so 200 % font text widths wrap as on a device.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp-notnight-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PageBarLargeFontTest {
    @get:Rule
    val compose = createComposeRule()

    private fun show(content: @Composable () -> Unit) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, 2f)) {
                PubkyMapsTheme(darkTheme = false) { content() }
            }
        }
        compose.waitForIdle()
    }

    private fun layoutOf(text: String): TextLayoutResult {
        val nodes = compose.onAllNodesWithText(text, useUnmergedTree = true).fetchSemanticsNodes()
        assertEquals("nodes showing $text", 1, nodes.size)
        val results = mutableListOf<TextLayoutResult>()
        nodes
            .single()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return results.single()
    }

    private fun assertWholeOnMoreLines(text: String) {
        val layout = layoutOf(text)
        assertFalse("$text is cut", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))
        assertTrue("$text fits one line at 200 %, so this checks nothing", layout.lineCount > 1)
    }

    @Test
    fun bookmarkedPlacesTitleWrapsWholeWithShareButton() {
        val row = SavedRow(PLACE_URI, "Conditorei Schober", Kept.Private, point = GeoPoint(47.37, 8.54), summary = "Café")
        show {
            SavedScreen(
                SavedScreenState(places = listOf(row), lists = emptyList(), signedIn = true),
                onOpen = { _, _ -> },
                onBack = {},
                onShareFile = {},
            )
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()
        assertWholeOnMoreLines("Bookmarked places")
    }

    @Test
    fun collectionTitleWrapsWholeWithShareButton() {
        val row = SavedRow(PLACE_URI, "Conditorei Schober", Kept.Private, point = GeoPoint(47.37, 8.54), summary = "Café")
        val list = OwnList("phone:1", Kept.Phone, LONG_COLLECTION, listOf(PLACE_URI))
        show {
            SavedScreen(
                SavedScreenState(places = listOf(row), lists = listOf(list), signedIn = true),
                onOpen = { _, _ -> },
                onBack = {},
                onShareFile = {},
            )
        }
        compose.onNodeWithText(LONG_COLLECTION).performClick()
        compose.waitForIdle()
        assertWholeOnMoreLines(LONG_COLLECTION)
    }

    @Test
    fun notePageTitleAndPlaceWrapWholeWithVerticalPadding() {
        val target = NoteTarget(GeoPoint(47.3722, 8.5446), "Conditorei Schober", OsmId(OsmType.Node, 270803095))
        show {
            NotePage(
                target = target,
                text = "Closed for good.",
                onTextChange = {},
                send = null,
                onSend = {},
                onClose = {},
            )
        }
        assertWholeOnMoreLines("Report a map problem")
        assertWholeOnMoreLines("Conditorei Schober")
        val titleBounds = compose.onNodeWithText("Report a map problem", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val placeBounds = compose.onNodeWithText("Conditorei Schober", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val badgeBounds = compose.onNodeWithText("Public", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("top breathing room above title: $titleBounds", titleBounds.top >= 8.dp - 0.5.dp)
        assertTrue(
            "breathing room between place subtitle ($placeBounds) and Public badge ($badgeBounds)",
            badgeBounds.top - placeBounds.bottom >= 16.dp - 0.5.dp,
        )
    }

    @Test
    fun longServerListTitleWrapsWhole() {
        show {
            ServerListScreen(
                service = Service.Overpass,
                settings = AppSettings(),
                onUpdate = {},
                onAddServer = {},
                onBack = {},
            )
        }
        assertWholeOnMoreLines("Place details and map layers")
    }

    @Test
    fun longRegionPageTitleWrapsWhole() {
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
        val tree = RegionTree(manifest)
        val ui =
            RegionsUi(
                catalog = CatalogState(loaded = true, tree = tree),
                phone = RegionsState(loaded = true),
                network = NetworkKind.Unmetered,
                wifiOnly = true,
            )
        show { RegionPageScreen("bih", ui, RegionActions(), onBack = {}) }
        assertWholeOnMoreLines("Bosnia and Herzegovina")
    }
}
