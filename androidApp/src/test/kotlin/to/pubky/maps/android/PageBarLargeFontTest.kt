package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Button
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.click
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.github.takahirom.roborazzi.captureRoboImage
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
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.net.NetworkKind
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.OfflineMapsScreen
import to.pubky.maps.offline.OfflineMapsState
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
import to.pubky.maps.osm.OsmAccountScreen
import to.pubky.maps.osm.OsmAccountState
import to.pubky.maps.routes.RenameSavedRoutePage
import to.pubky.maps.settings.OpenInAppsScreen
import to.pubky.maps.settings.ServerListScreen
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.Kept
import to.pubky.maps.write.OwnList
import to.pubky.maps.write.OwnPost
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.write.WritePage
import to.pubky.maps.you.EditPostPage
import to.pubky.maps.you.YouPostItem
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

    private fun show(
        widthDp: Int? = null,
        fontScale: Float = 2f,
        layoutDirection: LayoutDirection = LayoutDirection.Ltr,
        content: @Composable () -> Unit,
    ) {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale),
                LocalLayoutDirection provides layoutDirection,
            ) {
                PubkyMapsTheme(darkTheme = false) {
                    if (widthDp != null) {
                        Box(Modifier.width(widthDp.dp)) { content() }
                    } else {
                        content()
                    }
                }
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

    private fun assertNoBrokenWords(text: String) {
        val layout = layoutOf(text)
        assertFalse("$text is cut", layout.didOverflowHeight || (0 until layout.lineCount).any(layout::isLineEllipsized))
        for (line in 0 until layout.lineCount - 1) {
            val lineEnd = layout.getLineEnd(line, visibleEnd = true)
            if (lineEnd > 0 && lineEnd < text.length) {
                val before = text[lineEnd - 1]
                val after = text[lineEnd]
                assertTrue(
                    "\"$text\" broke mid-word between '$before' and '$after' at line $line (lines=${layout.lineCount})",
                    before.isWhitespace() || after.isWhitespace(),
                )
            }
        }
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

    @Test
    fun editCollectionTitleDoesNotBreakWordsOnNarrowPhoneAtLargeFont() {
        val list =
            OwnList(
                uri = "pubky://me/pub/social/v1/posts/1",
                kept = Kept.Public,
                name = "Coffee in Zürich",
                items = listOf(PLACE_URI),
            )
        show(widthDp = 280) {
            SavedScreen(
                SavedScreenState(
                    places = emptyList(),
                    lists = listOf(list),
                    names = mapOf(PLACE_URI to "Conditorei Schober"),
                    signedIn = true,
                ),
                onOpen = { _, _ -> },
                onBack = {},
                onUpdateList = { _, _ -> },
                initialCollection = list.uri,
            )
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.waitForIdle()
        assertNoBrokenWords("Edit collection")
        val saveBounds = compose.onNodeWithText("Save", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val titleBounds = compose.onNodeWithText("Edit collection", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("title ($titleBounds) stacks below Save ($saveBounds)", titleBounds.top >= saveBounds.bottom)
        assertTrue("title keeps 16 dp start margin: $titleBounds", titleBounds.left >= 16.dp - 0.5.dp)
        compose.onRoot().captureRoboImage("screenshots/page-bar-edit-collection-large-font-split-phone-light.png")
    }

    @Test
    fun editCollectionTitleStaysBesideSaveAtNormalFontOnNarrowPhone() {
        val list =
            OwnList(
                uri = "pubky://me/pub/social/v1/posts/1",
                kept = Kept.Public,
                name = "Coffee in Zürich",
                items = listOf(PLACE_URI),
            )
        show(widthDp = 280, fontScale = 1f) {
            SavedScreen(
                SavedScreenState(
                    places = emptyList(),
                    lists = listOf(list),
                    names = mapOf(PLACE_URI to "Conditorei Schober"),
                    signedIn = true,
                ),
                onOpen = { _, _ -> },
                onBack = {},
                onUpdateList = { _, _ -> },
                initialCollection = list.uri,
            )
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.waitForIdle()
        assertNoBrokenWords("Edit collection")
        val saveBounds = compose.onNodeWithText("Save", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val titleBounds = compose.onNodeWithText("Edit collection", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("1x title ($titleBounds) stays beside Save ($saveBounds)", titleBounds.top < saveBounds.bottom)
        assertTrue("1x title ends before Save: $titleBounds vs $saveBounds", titleBounds.right <= saveBounds.left)
    }

    @Test
    fun editCollectionTitleAlignsAtEndInRtlWhenStacked() {
        val list =
            OwnList(
                uri = "pubky://me/pub/social/v1/posts/1",
                kept = Kept.Public,
                name = "Coffee in Zürich",
                items = listOf(PLACE_URI),
            )
        show(widthDp = 280, layoutDirection = LayoutDirection.Rtl) {
            SavedScreen(
                SavedScreenState(
                    places = emptyList(),
                    lists = listOf(list),
                    names = mapOf(PLACE_URI to "Conditorei Schober"),
                    signedIn = true,
                ),
                onOpen = { _, _ -> },
                onBack = {},
                onUpdateList = { _, _ -> },
                initialCollection = list.uri,
            )
        }
        compose.onNodeWithContentDescription("Edit collection").performClick()
        compose.waitForIdle()
        assertNoBrokenWords("Edit collection")
        val saveBounds = compose.onNodeWithText("Save", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val titleBounds = compose.onNodeWithText("Edit collection", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("RTL title ($titleBounds) stacks below Save ($saveBounds)", titleBounds.top >= saveBounds.bottom)
        assertTrue("RTL title keeps 16 dp right margin: $titleBounds", 280.dp - titleBounds.right >= 16.dp - 0.5.dp)
    }

    @Test
    fun editPostTitleDoesNotBreakWordsOnNarrowPhoneAtLargeFont() {
        val item =
            YouPostItem(
                place = PLACE_URI,
                placeName = "Conditorei Schober",
                text = "Great coffee",
                at = 1_700_000_000_000L,
                photo = false,
                pending = false,
                uri = "pubky://me/pub/social/v1/posts/2",
                photoAttachments = emptyList(),
                attachmentAlts = emptyList(),
                rawPost =
                    OwnPost(
                        place = PLACE_URI,
                        text = "Great coffee",
                        at = 1_700_000_000_000L,
                        uri = "pubky://me/pub/social/v1/posts/2",
                        kind = "note",
                    ),
                hasText = true,
                canEdit = true,
                canDelete = true,
            )
        show(widthDp = 280) {
            EditPostPage(
                item = item,
                nexusServers = emptyList(),
                onSave = {},
                onClose = {},
            )
        }
        assertNoBrokenWords("Edit post")
    }

    @Test
    fun renameRouteTitleDoesNotBreakWordsOnNarrowPhoneAtLargeFont() {
        show(widthDp = 280) {
            RenameSavedRoutePage(
                initialName = "Morning walk",
                onSave = {},
                onClose = {},
            )
        }
        assertNoBrokenWords("Rename route")
    }

    @Test
    fun openStreetMapAccountTitleDoesNotBreakWordsOnNarrowPhoneAtLargeFont() {
        show(widthDp = 280) {
            OsmAccountScreen(
                state = OsmAccountState.SignedOut(),
                activeServer = ServerDefaults.lists[Service.OsmApi].first().copy(name = "OSM"),
                onSignIn = {},
                onOpenBrowser = {},
                onCancelSignIn = {},
                onRefresh = {},
                onSignOut = {},
                onOpenMapNotesServers = {},
                onBack = {},
            )
        }
        assertNoBrokenWords("OpenStreetMap")
        compose.onRoot().captureRoboImage("screenshots/page-bar-osm-account-large-font-split-phone-light.png")
    }

    @Test
    fun notePageTitleDoesNotBreakWordsOnNarrowPhoneAtLargeFont() {
        val target = NoteTarget(GeoPoint(47.3722, 8.5446), "Conditorei Schober", OsmId(OsmType.Node, 270803095))
        show(widthDp = 280) {
            NotePage(
                target = target,
                text = "Closed for good.",
                onTextChange = {},
                send = null,
                onSend = {},
                onClose = {},
            )
        }
        assertNoBrokenWords("Report a map problem")
        assertNoBrokenWords("Conditorei Schober")
    }

    @Test
    fun writePageStacksLongWordBesideAction() {
        show(widthDp = 280) {
            WritePage(
                title = "OpenStreetMap",
                place = null,
                onClose = {},
                action = { Button(onClick = {}) { Text("Save") } },
            ) {}
        }
        assertNoBrokenWords("OpenStreetMap")
        val saveBounds = compose.onNodeWithText("Save", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val titleBounds = compose.onNodeWithText("OpenStreetMap", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue("title ($titleBounds) stacks below Save ($saveBounds)", titleBounds.top >= saveBounds.bottom)
        assertTrue("title keeps 16 dp start margin: $titleBounds", titleBounds.left >= 16.dp - 0.5.dp)
    }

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

    private fun assertOfflineSearchStaysBesideButtons(
        widthDp: Int,
        fontScale: Float,
    ) {
        val ui = sampleRegionsUi()
        show(widthDp = widthDp, fontScale = fontScale) {
            OfflineMapsScreen(
                state = OfflineMapsState.Ready(emptyList()),
                onDownloadArea = {},
                onResume = {},
                onDelete = {},
                onBack = {},
                regions = ui,
                regionActions = RegionActions(),
            )
        }
        compose.onNodeWithContentDescription("Search regions").performClick()
        compose.waitForIdle()
        val initialClose = compose.onNodeWithContentDescription("Close search").getUnclippedBoundsInRoot()
        val initialField = compose.onNodeWithContentDescription("Search regions by name").getUnclippedBoundsInRoot()

        val fieldNode = compose.onNodeWithContentDescription("Search regions by name")
        fieldNode.performTextInput("Bosnia and Herzegovina - Federation of Bosnia and Herzegovina")
        compose.waitForIdle()

        val typedClose = compose.onNodeWithContentDescription("Close search").getUnclippedBoundsInRoot()
        val typedClear = compose.onNodeWithContentDescription("Clear search").getUnclippedBoundsInRoot()
        val typedField = compose.onNodeWithContentDescription("Search regions by name").getUnclippedBoundsInRoot()
        assertTrue(
            "Search field ($typedField) jumped below Close ($typedClose) at $widthDp dp / ${fontScale}x",
            typedField.top < typedClose.bottom,
        )
        assertTrue(
            "Search field ($typedField) must stay before Clear ($typedClear) at $widthDp dp / ${fontScale}x",
            typedField.right <= typedClear.left + 0.5.dp,
        )
        assertEquals(initialClose.bottom.value, typedClose.bottom.value, 0.5f)
        assertEquals(initialField.top.value, typedField.top.value, 0.5f)
        assertEquals(initialField.bottom.value, typedField.bottom.value, 0.5f)

        fieldNode.performTextReplacement("Bosnia")
        compose.waitForIdle()
        val shortenedField = compose.onNodeWithContentDescription("Search regions by name").getUnclippedBoundsInRoot()
        val shortenedClose = compose.onNodeWithContentDescription("Close search").getUnclippedBoundsInRoot()
        assertEquals(initialClose.bottom.value, shortenedClose.bottom.value, 0.5f)
        assertEquals(initialField.top.value, shortenedField.top.value, 0.5f)
        assertEquals(initialField.bottom.value, shortenedField.bottom.value, 0.5f)
    }

    @Test
    fun offlineMapsSearchFieldStaysBesideButtonsAtNormalFont() {
        assertOfflineSearchStaysBesideButtons(widthDp = 412, fontScale = 1f)
    }

    @Test
    fun offlineMapsSearchFieldStaysBesideButtonsAtLargeFontOnNarrowPhone() {
        assertOfflineSearchStaysBesideButtons(widthDp = 280, fontScale = 2f)
    }

    @Test
    fun tappingEmptyPartOfPageBarDoesNotClickRowScrolledUnderIt() {
        var updates = 0
        show(widthDp = 412, fontScale = 1f) {
            Box(Modifier.width(412.dp).height(320.dp)) {
                OpenInAppsScreen(
                    settings = AppSettings(),
                    onUpdate = { updates++ },
                    onBack = {},
                )
            }
        }
        val backBounds = compose.onNodeWithContentDescription("Back").getUnclippedBoundsInRoot()
        val titleBounds = compose.onNodeWithText("Open in other apps").getUnclippedBoundsInRoot()
        val barBottom = backBounds.bottom + 4.dp
        val density = compose.density
        val barBottomPx = with(density) { barBottom.toPx() }
        var hiddenRowRect: androidx.compose.ui.geometry.Rect? = null
        repeat(6) {
            hiddenRowRect =
                compose
                    .onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsProperties.ToggleableState))
                    .fetchSemanticsNodes()
                    .map { it.boundsInRoot }
                    .firstOrNull { it.top < barBottomPx && it.bottom > 0f }
            if (hiddenRowRect != null) return@repeat
            compose.onRoot().performTouchInput {
                swipeUp(startY = bottom * 0.85f, endY = bottom * 0.45f)
            }
            compose.waitForIdle()
        }
        val rowRect = requireNotNull(hiddenRowRect) { "Expected a scrolled SwitchRow behind the top bar" }

        val tapX = with(density) { ((titleBounds.right + 412.dp) / 2).toPx() }
        val tapY = (maxOf(0f, rowRect.top) + minOf(barBottomPx, rowRect.bottom)) / 2f
        compose.onRoot().performTouchInput {
            click(Offset(tapX, tapY))
        }
        compose.waitForIdle()
        assertEquals("Empty bar area should swallow tap instead of toggling scrolled row", 0, updates)
        val barHeightPx = with(density) { (backBounds.bottom + backBounds.top + 1.dp).toPx() }
        val traversalGroups =
            compose
                .onAllNodes(SemanticsMatcher.expectValue(SemanticsProperties.IsTraversalGroup, true), useUnmergedTree = true)
                .fetchSemanticsNodes()
        val barTraversalGroup = traversalGroups.any { it.boundsInRoot.bottom <= barHeightPx }
        assertTrue(
            "PageBar should expose its own TalkBack traversal group (<= $barHeightPx px), got ${traversalGroups.map { it.boundsInRoot }}",
            barTraversalGroup,
        )
    }

    @Test
    fun stackedPageBarMeasuresTitleWithinRemainingHeightUnderButtons() {
        val density = Density(1f, 2f)
        val maxBarHeightDp = 100.dp
        show(widthDp = 280, fontScale = 2f) {
            CompositionLocalProvider(LocalDensity provides density) {
                Box(Modifier.width(280.dp).height(maxBarHeightDp)) {
                    WritePage(
                        title = "OpenStreetMap",
                        place = null,
                        onClose = {},
                        action = { Button(onClick = {}) { Text("Save") } },
                    ) {}
                }
            }
        }
        val titleBounds = compose.onNodeWithText("OpenStreetMap", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "Stacked title ($titleBounds) must be measured inside remaining height ($maxBarHeightDp)",
            titleBounds.bottom <= maxBarHeightDp + 0.5.dp,
        )
    }
}
