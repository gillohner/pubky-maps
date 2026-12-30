package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.ForagingGridPickerUi
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingFindCell
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForagingRegion
import to.pubky.maps.place.ForagingSpecies
import to.pubky.maps.place.ForestType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.SpeciesForecast
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.time.Instant

/**
 * Large-font, narrow-phone, and RTL layout checks for the Foraging forecast sheet and ~1 km grid
 * picker.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class ForagingLargeFontTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    @Test
    fun inSeasonSpeciesMergesSemanticsAndStacksScoreBelowFullWidthDetailsAtLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(
                    foragingCell = sampleForecast(),
                    foragingForest =
                        ForagingForest(
                            osm = OsmId(OsmType.Relation, 77094),
                            lat = 47.3803291,
                            lon = 8.5841496,
                            name = "Zürichberg",
                            leafType = ForestType.Broadleaved,
                        ),
                    foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                    foragingNow = Instant.parse("2026-09-15T10:00:00Z"),
                    onCloseForagingCell = {},
                )
            }
        }
        compose.waitForIdle()

        // Merged node holds species, habitat, and score as one TalkBack item.
        compose
            .onNode(
                hasText("Chanterelle (Cantharellus cibarius)") and
                    hasText("Mixed and conifer moss · Prefers conifer or mixed") and
                    hasText("Good · 72"),
            ).assertIsDisplayed()

        val speciesNode = compose.onNodeWithText("Chanterelle (Cantharellus cibarius)", useUnmergedTree = true)
        val habitatNode = compose.onNodeWithText("Mixed and conifer moss · Prefers conifer or mixed", useUnmergedTree = true)
        val scoreNode = compose.onNodeWithText("Good · 72", useUnmergedTree = true)
        speciesNode.assertIsDisplayed()
        habitatNode.assertIsDisplayed()
        scoreNode.assertIsDisplayed()

        val speciesBounds = speciesNode.getUnclippedBoundsInRoot()
        val habitatBounds = habitatNode.getUnclippedBoundsInRoot()
        val scoreBounds = scoreNode.getUnclippedBoundsInRoot()

        // Species and habitat stay full width instead of squeezed left of the score.
        assertTrue(
            "Expected score (${scoreBounds.top}) below habitat (${habitatBounds.bottom})",
            scoreBounds.top >= habitatBounds.bottom - 1.dp,
        )
        assertTrue(
            "Expected species (${speciesBounds.right}) to use full width past score start (${scoreBounds.left})",
            speciesBounds.right >= scoreBounds.left - 8.dp,
        )
    }

    @Test
    fun inSeasonSpeciesWithoutScoreRendersCleanlyAtLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(
                    foragingCell = null,
                    foragingForest =
                        ForagingForest(
                            osm = OsmId(OsmType.Way, 965708024),
                            lat = 47.3697593,
                            lon = 8.5473506,
                            name = null,
                            leafType = ForestType.Needleleaved,
                        ),
                    foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                    foragingNow = Instant.parse("2026-09-15T10:00:00Z"),
                    onCloseForagingCell = {},
                )
            }
        }
        compose.waitForIdle()

        compose
            .onNode(
                hasText("Chanterelle (Cantharellus cibarius)") and
                    hasText("Mixed and conifer moss · Matches conifer forest"),
            ).assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-notnight-mdpi")
    fun unreachableFindsStacksTryAgainAndWorksWithoutRetryAtLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        var retried = 0
        var retryHandler by mutableStateOf<(() -> Unit)?>(value = { retried++ })
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(
                    foragingCell = sampleForecast(),
                    foragingCellFinds = emptyList(),
                    foragingFindsUnreachable = true,
                    onRetryForagingFinds = retryHandler,
                    foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                    foragingNow = Instant.parse("2026-09-15T10:00:00Z"),
                    onCloseForagingCell = {},
                )
            }
        }
        compose.waitForIdle()

        val noteNode = compose.onNodeWithText("Could not load Pubky finds.")
        val retryNode = compose.onNodeWithText("Try again")
        noteNode.assertIsDisplayed()
        retryNode.assertIsDisplayed()

        val noteBounds = noteNode.getUnclippedBoundsInRoot()
        val retryBounds = retryNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Try again (${retryBounds.top}) below note (${noteBounds.bottom})",
            retryBounds.top >= noteBounds.bottom - 1.dp,
        )

        retryNode.performClick()
        assertEquals(1, retried)

        retryHandler = null
        compose.waitForIdle()
        compose.onNodeWithText("Could not load Pubky finds.").assertIsDisplayed()
        compose.onNodeWithText("Try again").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w320dp-h640dp-notnight-mdpi")
    fun pickerActionsWrapCleanlyWithFullTouchTargetsAndClicksAtLargeFont() {
        RuntimeEnvironment.setFontScale(2f)
        var shared = 0
        var cancelled = 0
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(
                    foragingPicker =
                        ForagingGridPickerUi(
                            cell = ForagingFindCell(4739, 859),
                            region = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                            mushroomPickingBans = true,
                            now = Instant.parse("2026-09-15T10:00:00Z"),
                            onShareHere = { shared++ },
                            onCancel = { cancelled++ },
                        ),
                )
            }
        }
        compose.waitForIdle()

        val cancelNode = compose.onNodeWithText("Cancel")
        val shareNode = compose.onNodeWithText("Share here")
        val cancelBounds = cancelNode.getUnclippedBoundsInRoot()
        val shareBounds = shareNode.getUnclippedBoundsInRoot()
        assertTrue(
            "Expected Share here (${shareBounds.top}) on its own row below Cancel (${cancelBounds.bottom})",
            shareBounds.top >= cancelBounds.bottom - 1.dp,
        )
        assertTrue(
            "Expected Share here height (${shareBounds.bottom - shareBounds.top}) >= 48 dp",
            shareBounds.bottom - shareBounds.top >= 47.dp,
        )

        shareNode.performClick()
        cancelNode.performClick()
        assertEquals(1, shared)
        assertEquals(1, cancelled)
    }

    @Test
    fun findsAreaRowLeavesGapBeforeOpenInNewIconAndOpensPlace() {
        var opened: PlaceRef? = null
        compose.setContent {
            PubkyMapsTheme {
                PlaceholderMap(
                    foragingCell = sampleForecast(),
                    foragingCellFinds =
                        listOf(
                            ForagingFindArea(
                                ForagingFindCell(4736, 855),
                                count = 12,
                                speciesHints = listOf("Chanterelle", "Porcini", "Morel", "Oyster mushroom"),
                            ),
                        ),
                    onOpenForagingPlace = { opened = it },
                    foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                    foragingNow = Instant.parse("2026-09-15T10:00:00Z"),
                    onCloseForagingCell = {},
                )
            }
        }
        compose.waitForIdle()

        val rowText = "47.36° N, 8.55° E · 12 finds · Chanterelle, Porcini, Morel, Oyster mushroom"
        val rowNode = compose.onNodeWithText(rowText)
        val textNode = compose.onNodeWithText(rowText, useUnmergedTree = true)
        rowNode.assertIsDisplayed()
        val rowBounds = rowNode.getUnclippedBoundsInRoot()
        val textBounds = textNode.getUnclippedBoundsInRoot()
        // Leave >= 8 dp gap between wrapped text and the 24 dp OpenInNew icon at the row's end.
        assertTrue(
            "Expected text right (${textBounds.right}) <= row right - 32 dp (${rowBounds.right - 32.dp})",
            textBounds.right <= rowBounds.right - 31.dp,
        )

        rowNode.performClick()
        assertEquals("geo:47.36,8.55", opened?.uri)
    }

    @Test
    fun rtlLargeFontKeepsFindsIconGapAndStacksScoreAtStartEdge() {
        RuntimeEnvironment.setFontScale(2f)
        compose.setContent {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                PubkyMapsTheme {
                    PlaceholderMap(
                        foragingCell = sampleForecast(),
                        foragingCellFinds =
                            listOf(
                                ForagingFindArea(
                                    ForagingFindCell(4736, 855),
                                    count = 12,
                                    speciesHints = listOf("Chanterelle", "Porcini", "Morel", "Oyster mushroom"),
                                ),
                            ),
                        onOpenForagingPlace = {},
                        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                        foragingNow = Instant.parse("2026-09-15T10:00:00Z"),
                        onCloseForagingCell = {},
                    )
                }
            }
        }
        compose.waitForIdle()

        val rowText = "47.36° N, 8.55° E · 12 finds · Chanterelle, Porcini, Morel, Oyster mushroom"
        val rowBounds = compose.onNodeWithText(rowText).getUnclippedBoundsInRoot()
        val textBounds = compose.onNodeWithText(rowText, useUnmergedTree = true).getUnclippedBoundsInRoot()
        // In RTL the trailing OpenInNew icon sits at the left edge of the row.
        assertTrue(
            "Expected RTL text left (${textBounds.left}) >= row left + 32 dp (${rowBounds.left + 32.dp})",
            textBounds.left >= rowBounds.left + 31.dp,
        )

        val habitatBounds = compose.onNodeWithText("Mixed and conifer moss", useUnmergedTree = true).getUnclippedBoundsInRoot()
        val scoreBounds = compose.onNodeWithText("Good · 72", useUnmergedTree = true).getUnclippedBoundsInRoot()
        assertTrue(
            "Expected score (${scoreBounds.top}) below habitat (${habitatBounds.bottom})",
            scoreBounds.top >= habitatBounds.bottom - 1.dp,
        )
    }

    private fun sampleForecast(): ForagingForecast =
        ForagingForecast(
            cell = ForagingCell(473, 85),
            score = 72,
            rating = ForagingRating.Good,
            rain14dMm = 42.0,
            rainRecent5dMm = 14.0,
            tempMean7dC = 14.0,
            tempMin7dC = 8.0,
            inSeason =
                listOf(
                    SpeciesForecast(ForagingSpecies.Chanterelle, 72, ForagingRating.Good),
                    SpeciesForecast(ForagingSpecies.Porcini, 68, ForagingRating.Good),
                ),
            fetchedAt = 1_700_000_000_000L,
        )
}
