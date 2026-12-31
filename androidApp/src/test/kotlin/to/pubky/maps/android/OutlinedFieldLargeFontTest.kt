package to.pubky.maps.android

import android.graphics.Color
import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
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
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.osm.OsmAddPlaceFormState
import to.pubky.maps.osm.OsmAddPlacePage
import to.pubky.maps.osm.OsmUser
import to.pubky.maps.search.OsmPlaceCategory
import to.pubky.maps.search.OsmTag
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.write.FoundChoices
import to.pubky.maps.write.Kept
import to.pubky.maps.write.SavedRow
import to.pubky.maps.write.SavedScreen
import to.pubky.maps.write.SavedScreenState
import to.pubky.maps.write.TypedForm
import to.pubky.maps.write.TypedKind
import to.pubky.maps.write.TypedPostPage

/**
 * Single-line outlined fields whose placeholder wraps across lines at 200 % font on narrow 280 dp
 * split phones keep their cursor aligned with line 1 of the wrapped placeholder instead of centred
 * across all placeholder lines, while standard 100 % font layouts stay 56 dp tall.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class OutlinedFieldLargeFontTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val places =
        listOf(
            SavedRow(
                "https://www.openstreetmap.org/node/1",
                "Coop",
                Kept.Phone,
                point = GeoPoint(47.37586, 8.54253),
                summary = "Supermarket · Bahnhofbrücke 1, 8001 Zürich",
                savedAt = 200L,
            ),
            SavedRow(
                "https://www.openstreetmap.org/node/270803095",
                "Conditorei Schober",
                Kept.Private,
                point = GeoPoint(47.37159, 8.54531),
                summary = "Café · Napfgasse 4, 8001 Zürich",
                savedAt = 100L,
            ),
        )

    private fun layoutOf(text: String): TextLayoutResult {
        val results = mutableListOf<TextLayoutResult>()
        compose
            .onAllNodesWithText(text, useUnmergedTree = true)[0]
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action
            ?.invoke(results)
        return results.single()
    }

    private fun assertCursorOnFirstPlaceholderLine(
        fieldNode: SemanticsNodeInteraction,
        placeholderText: String,
    ) {
        val placeholderNode = compose.onAllNodesWithText(placeholderText, useUnmergedTree = true)[0]
        val fieldBounds = fieldNode.getUnclippedBoundsInRoot()
        val placeholderBounds = placeholderNode.getUnclippedBoundsInRoot()
        val layout = layoutOf(placeholderText)
        assertTrue("Expected '$placeholderText' to wrap onto >= 2 lines, got ${layout.lineCount}", layout.lineCount >= 2)
        assertFalse("Expected '$placeholderText' not to overflow height", layout.didOverflowHeight)

        val density = compose.density.density
        val bitmap = fieldNode.captureToImage().asAndroidBitmap()
        // Exclude the outer 6 px outline stroke and focus only on the interior horizontal band of the placeholder.
        val xStart = ((placeholderBounds.left - fieldBounds.left).value * density).toInt().coerceIn(6, bitmap.width - 12)
        val xEnd = ((placeholderBounds.right - fieldBounds.left).value * density).toInt().coerceIn(xStart + 6, bitmap.width - 6)
        val placeholderTopPx = ((placeholderBounds.top - fieldBounds.top).value * density).toInt().coerceAtLeast(6)
        val line1BottomPx = placeholderTopPx + layout.getLineBottom(0).toInt()
        val line2TopPx = placeholderTopPx + layout.getLineTop(1).toInt()
        val yEnd =
            (placeholderTopPx + layout.getLineBottom(layout.lineCount - 1).toInt())
                .coerceAtMost(bitmap.height - 6)
                .coerceAtLeast(line2TopPx + 1)

        val cursorRows =
            (placeholderTopPx until yEnd).filter { y ->
                (xStart until xEnd).any { x ->
                    val pixel = bitmap.getPixel(x, y)
                    Color.green(pixel) - Color.red(pixel) > 40 && Color.blue(pixel) - Color.red(pixel) > 30
                }
            }
        assertTrue("Expected focused teal cursor in ${bitmap.width}x${bitmap.height} bitmap", cursorRows.isNotEmpty())
        assertTrue(
            "Expected cursor on line 1 ($placeholderTopPx..$line1BottomPx) above line 2 ($line2TopPx), got rows ${cursorRows.first()}..${cursorRows.last()}",
            cursorRows.first() <= placeholderTopPx + 6 && cursorRows.last() <= line1BottomPx + 4 && cursorRows.last() < line2TopPx,
        )
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp")
    fun bookmarksFilterWrapsHintAlignsCursorOnLineOneAndShrinksOnTypingAtLargeFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    SavedScreen(
                        state = SavedScreenState(places = places, lists = emptyList(), signedIn = true),
                        onOpen = { _, _ -> },
                        onBack = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()

        val fieldNode = compose.onNode(hasSetTextAction() and hasText("Filter bookmarks"))
        val emptyBounds = fieldNode.getUnclippedBoundsInRoot()
        fieldNode.performClick()
        compose.waitForIdle()
        assertTrue(fieldNode.fetchSemanticsNode().config.getOrElse(SemanticsProperties.Focused) { false })
        assertCursorOnFirstPlaceholderLine(fieldNode, "Filter bookmarks")
        compose.onRoot().captureRoboImage("screenshots/write-saved-bookmarks-filter-large-font-splitphone-light.png")

        fieldNode.performTextInput("Coop")
        compose.waitForIdle()
        val typedBounds = compose.onNode(hasSetTextAction() and hasText("Coop")).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected single-line typed height < wrapped placeholder height ($emptyBounds), got $typedBounds",
            (typedBounds.bottom - typedBounds.top) < (emptyBounds.bottom - emptyBounds.top) - 16.dp,
        )
        compose.onNodeWithContentDescription("Clear filter").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Conditorei Schober").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp")
    fun bookmarksFilterAlignsCursorOnLineOneInRtlAtLargeFont() {
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    SavedScreen(
                        state = SavedScreenState(places = places, lists = emptyList(), signedIn = true),
                        onOpen = { _, _ -> },
                        onBack = {},
                    )
                }
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()

        val fieldNode = compose.onNode(hasSetTextAction() and hasText("Filter bookmarks"))
        fieldNode.performClick()
        compose.waitForIdle()
        assertCursorOnFirstPlaceholderLine(fieldNode, "Filter bookmarks")
    }

    @Test
    fun bookmarksFilterKeepsStandardHeightAtNormalFont() {
        compose.setContent {
            PubkyMapsTheme {
                SavedScreen(
                    state = SavedScreenState(places = places, lists = emptyList(), signedIn = true),
                    onOpen = { _, _ -> },
                    onBack = {},
                )
            }
        }
        compose.onNodeWithText("Bookmarked places").performClick()
        compose.waitForIdle()

        val fieldBounds = compose.onNode(hasSetTextAction() and hasText("Filter bookmarks")).getUnclippedBoundsInRoot()
        assertEquals(56f, (fieldBounds.bottom - fieldBounds.top).value, 0.5f)
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp")
    fun osmAddPlaceSearchTypeAlignsCursorOnLineOneWhenFocusedAtLargeFont() {
        var query by mutableStateOf("")
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    OsmAddPlacePage(
                        point = GeoPoint(47.3722, 8.5446),
                        form = OsmAddPlaceFormState(),
                        onFormChange = {},
                        categoryQuery = query,
                        onCategoryQueryChange = { query = it },
                        categories = listOf(OsmPlaceCategory(OsmTag("amenity", "cafe"), "Café", allowsUnnamed = false)),
                        nearbyPlaces = emptyList(),
                        fetchingNearby = false,
                        nearbyError = null,
                        reviewing = false,
                        onReview = {},
                        onBackToForm = {},
                        comment = "",
                        onCommentChange = {},
                        send = null,
                        onSend = {},
                        onConfirmNearbyAndSend = {},
                        onSwitchToEdit = {},
                        onClose = {},
                        osmUser = OsmUser(1L, "AdaMapper"),
                    )
                }
            }
        }
        compose.waitForIdle()

        val fieldNode = compose.onNode(hasSetTextAction() and hasText("Search place type"))
        fieldNode.performScrollTo()
        fieldNode.performClick()
        compose.waitForIdle()
        val emptyBounds = fieldNode.getUnclippedBoundsInRoot()
        assertCursorOnFirstPlaceholderLine(fieldNode, "e.g. café, bakery, toilets")

        fieldNode.performTextInput("cafe")
        compose.waitForIdle()
        val typedBounds = compose.onNode(hasSetTextAction() and hasText("cafe")).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected single-line typed height < wrapped placeholder height ($emptyBounds), got $typedBounds",
            (typedBounds.bottom - typedBounds.top) < (emptyBounds.bottom - emptyBounds.top) - 16.dp,
        )
    }

    @Test
    fun osmAddPlaceSearchTypeKeepsStandardHeightAtNormalFont() {
        var query by mutableStateOf("")
        compose.setContent {
            PubkyMapsTheme {
                OsmAddPlacePage(
                    point = GeoPoint(47.3722, 8.5446),
                    form = OsmAddPlaceFormState(),
                    onFormChange = {},
                    categoryQuery = query,
                    onCategoryQueryChange = { query = it },
                    categories = listOf(OsmPlaceCategory(OsmTag("amenity", "cafe"), "Café", allowsUnnamed = false)),
                    nearbyPlaces = emptyList(),
                    fetchingNearby = false,
                    nearbyError = null,
                    reviewing = false,
                    onReview = {},
                    onBackToForm = {},
                    comment = "",
                    onCommentChange = {},
                    send = null,
                    onSend = {},
                    onConfirmNearbyAndSend = {},
                    onSwitchToEdit = {},
                    onClose = {},
                    osmUser = OsmUser(1L, "AdaMapper"),
                )
            }
        }
        compose.waitForIdle()

        val fieldBounds = compose.onNode(hasSetTextAction() and hasText("Search place type")).getUnclippedBoundsInRoot()
        // 56 dp box + 8 dp Material 3 minimizedLabelHalfHeight top padding.
        assertEquals(64f, (fieldBounds.bottom - fieldBounds.top).value, 0.5f)
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp")
    fun typedPostWikidataFieldAlignsCursorOnLineOneWhenFocusedAtLargeFont() {
        var form by mutableStateOf(TypedForm(kind = TypedKind.Found))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    TypedPostPage(
                        placeName = "Uetliberg",
                        form = form,
                        onFormChange = { form = it },
                        choices = FoundChoices.of("https://www.openstreetmap.org/way/26286213", GeoPoint(47.3494, 8.4919)),
                        grant = TypedPostsGrant.Allowed,
                        onPost = {},
                        onSignInAgain = {},
                        onClose = {},
                        publicExplained = true,
                    )
                }
            }
        }
        compose.waitForIdle()

        val fieldNode = compose.onNode(hasSetTextAction() and hasText("Wikidata page (optional)"))
        fieldNode.performScrollTo()
        fieldNode.performClick()
        compose.waitForIdle()
        assertCursorOnFirstPlaceholderLine(fieldNode, "https://www.wikidata.org/wiki/Q188749")
    }

    @Test
    @Config(qualifiers = "w280dp-h640dp")
    fun typedPostWikidataFieldAlignsCursorOnLineOneInRtlAndReportsErrorSemantics() {
        var form by mutableStateOf(TypedForm(kind = TypedKind.Found))
        compose.setContent {
            val density = LocalDensity.current
            CompositionLocalProvider(
                LocalDensity provides Density(density.density, fontScale = 2f),
                LocalLayoutDirection provides LayoutDirection.Rtl,
            ) {
                PubkyMapsTheme {
                    TypedPostPage(
                        placeName = "Uetliberg",
                        form = form,
                        onFormChange = { form = it },
                        choices = FoundChoices.of("https://www.openstreetmap.org/way/26286213", GeoPoint(47.3494, 8.4919)),
                        grant = TypedPostsGrant.Allowed,
                        onPost = {},
                        onSignInAgain = {},
                        onClose = {},
                        publicExplained = true,
                    )
                }
            }
        }
        compose.waitForIdle()

        val fieldNode = compose.onNode(hasSetTextAction() and hasText("Wikidata page (optional)"))
        fieldNode.performScrollTo()
        fieldNode.performClick()
        compose.waitForIdle()
        assertCursorOnFirstPlaceholderLine(fieldNode, "https://www.wikidata.org/wiki/Q188749")

        fieldNode.performTextInput("not a url")
        compose.waitForIdle()
        val typedNode = compose.onNode(hasSetTextAction() and hasText("not a url"))
        assertTrue(
            "Expected SemanticsProperties.Error on invalid Wikidata input",
            SemanticsProperties.Error in typedNode.fetchSemanticsNode().config,
        )
    }
}
