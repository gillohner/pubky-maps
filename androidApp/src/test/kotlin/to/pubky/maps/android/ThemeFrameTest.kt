package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapTheme
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.MapThemeUi
import to.pubky.maps.map.NatureThemeUiState
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.natureThemeSlot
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
import to.pubky.maps.place.SpeciesForecast
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop
import kotlin.time.Instant

/**
 * UI and screenshot tests for the **Nature** theme frame ([to.pubky.maps.map.ThemeBar],
 * [natureThemeSlot]): opening from Search, closing back to the normal map, pinning, and showing
 * today's Foraging forecast (or zoomed-out / offline / unreachable states) inside the theme sheet.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
@OptIn(ExperimentalRoborazziApi::class)
class ThemeFrameTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var activeTheme by mutableStateOf<MapTheme?>(null)
    private var pinned by mutableStateOf(false)
    private var sheetStop by mutableStateOf(SheetStop.Lowest)
    private var searchState by mutableStateOf(SearchState())
    private var usable by mutableStateOf(true)
    private var offlineMode by mutableStateOf(false)
    private var zoomedOut by mutableStateOf(false)
    private var unreachable by mutableStateOf(false)
    private var loading by mutableStateOf(false)
    private var forecast by mutableStateOf<ForagingForecast?>(sampleForecast())
    private var foragingCell by mutableStateOf<ForagingForecast?>(null)
    private var forest by mutableStateOf<ForagingForest?>(null)
    private var foragingForest by mutableStateOf<ForagingForest?>(null)
    private var foragingFind by mutableStateOf<ForagingFindArea?>(null)
    private var toggled: Pair<MapDetail, Boolean>? = null
    private var region by mutableStateOf<CellRegionLookup?>(CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")))
    private var placePage by mutableStateOf<PlacePageSlot?>(null)
    private var zoomInClicks = 0
    private var retryClicks = 0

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
            fetchedAt = 0L,
        )

    private fun show() {
        compose.setContent {
            PubkyMapsTheme {
                val themeUi =
                    if (activeTheme == MapTheme.Nature) {
                        MapThemeUi(
                            theme = MapTheme.Nature,
                            pinned = pinned,
                            onPinnedChange = { pinned = it },
                            onClose = {
                                activeTheme = null
                                forest = null
                            },
                            slot =
                                natureThemeSlot(
                                    state =
                                        NatureThemeUiState(
                                            usable = usable,
                                            offlineMode = offlineMode,
                                            zoomedOut = zoomedOut,
                                            unreachable = unreachable,
                                            loading = loading,
                                            centerLat = 47.35,
                                            forecast = forecast,
                                            forest = forest,
                                            cellFinds = listOf(ForagingFindArea(ForagingFindCell(4736, 855), 2, listOf("Chanterelle"))),
                                            region = region,
                                            now = Instant.parse("2026-09-15T10:00:00Z"),
                                            onZoomIn = { zoomInClicks++ },
                                            onRetry = { retryClicks++ },
                                            onShareFind = {},
                                            onOpenForestPlace = {},
                                            onClearTappedItem = if (forest != null) ({ forest = null }) else null,
                                        ),
                                    stop = sheetStop,
                                    onStopChange = { sheetStop = it },
                                ),
                        )
                    } else {
                        null
                    }
                PlaceholderMap(
                    search =
                        MapSearch(
                            state = searchState,
                            recents = emptyList(),
                            userLocation = null,
                            actions =
                                SearchActions(
                                    onStartEditing = { searchState = searchState.copy(mode = SearchMode.Editing) },
                                    onNature = {
                                        searchState = SearchState()
                                        sheetStop = SheetStop.Lowest
                                        activeTheme = MapTheme.Nature
                                    },
                                ),
                        ),
                    layers =
                        MapLayersUi(
                            MapLayerChoice.atStart(usable = usable),
                            onDetailChange = { detail, on -> toggled = detail to on },
                            activeTheme = activeTheme,
                        ),
                    foragingCell = foragingCell,
                    foragingForest = foragingForest,
                    foragingFind = foragingFind,
                    placePage = placePage,
                    theme = themeUi,
                )
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun opensFromSearchGridPinsAndClosesBackToNormalMap() {
        searchState = SearchState(mode = SearchMode.Editing)
        show()

        compose.onNode(hasText("Nature") and hasClickAction()).performClick()
        compose.waitForIdle()

        // Search bar is replaced by the Nature theme bar, and Forecast peeks at the bottom.
        compose.onNodeWithContentDescription("Close Nature").assertIsDisplayed()
        compose.onNodeWithText("Foraging forecast").assertIsDisplayed()
        compose.onNodeWithText("47.35° N, 8.55° E").assertIsDisplayed()
        compose.onNodeWithText("Good · 72 / 100").assertIsDisplayed()
        captureScreenRoboImage("screenshots/theme-nature-peek-phone-light.png")

        // Pinning keeps Nature's layers marked pinned; tapping Close restores the Search bar.
        assertFalse(pinned)
        compose.onNodeWithContentDescription("Pin Nature to map").performClick()
        compose.waitForIdle()
        assertTrue(pinned)
        compose.onNodeWithContentDescription("Unpin Nature from map").assertIsDisplayed()

        compose.onNodeWithContentDescription("Close Nature").performClick()
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Close Nature").assertDoesNotExist()
        compose.onNodeWithText("Search").assertIsDisplayed()
    }

    @Test
    fun zoomedOutOfflineAndUnreachableStatesOfferActionsAndLocalInSeasonList() {
        activeTheme = MapTheme.Nature
        sheetStop = SheetStop.Half
        forecast = null
        zoomedOut = true
        show()

        compose.onNodeWithText("Zoom in to see the weather forecast on the map.").assertIsDisplayed()
        compose.onNodeWithText("Zoom in").performClick()
        assertEquals(1, zoomInClicks)
        compose.onNodeWithText("In season").assertIsDisplayed()

        zoomedOut = false
        unreachable = true
        compose.waitForIdle()
        compose.onNodeWithText("Can't reach the foraging forecast.").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(1, retryClicks)

        unreachable = false
        usable = false
        offlineMode = true
        compose.waitForIdle()
        compose.onNodeWithText("Offline mode is on. Turn it off to load weather forecasts.").assertIsDisplayed()
    }

    @Test
    fun tappedForagingBadgeInThemeKeepsThemeBarReachableAndSuppressesModal() {
        activeTheme = MapTheme.Nature
        sheetStop = SheetStop.Half
        foragingCell = forecast
        show()

        // Tapping a badge inside Nature keeps ThemeBar + controls in TalkBack's reach instead of opening the modal.
        compose.onNodeWithContentDescription("Close Nature").assertIsDisplayed()
        compose.onNodeWithContentDescription("Pin Nature to map").assertIsDisplayed()
        compose.onNodeWithContentDescription("Close").assertDoesNotExist()
        // Only the theme's sheet shows the tapped cell, forest or find: never the old modal over it.
        compose.onAllNodesWithText("Foraging forecast", useUnmergedTree = true).assertCountEquals(1)
        foragingCell = null
        foragingForest = ForagingForest(OsmId(OsmType.Relation, 77094), 47.38, 8.58, "Zürichberg", ForestType.Broadleaved)
        compose.waitForIdle()
        compose.onAllNodesWithText("Foraging forecast", useUnmergedTree = true).assertCountEquals(1)
        foragingForest = null
        foragingFind = ForagingFindArea(ForagingFindCell(4736, 855), 2, listOf("Chanterelle"))
        compose.waitForIdle()
        compose.onAllNodesWithText("Foraging forecast", useUnmergedTree = true).assertCountEquals(1)
    }

    @Test
    fun togglingANormalLayerInTheThemeClosesTheThemeSoTheMapShowsIt() {
        activeTheme = MapTheme.Nature
        show()

        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Hiking").performClick()
        compose.waitForIdle()
        assertEquals(MapDetail.Hiking to true, toggled)
        assertEquals(null, activeTheme)
        compose.onNodeWithContentDescription("Close Nature").assertDoesNotExist()
    }

    @Test
    fun forecastThatNeverCameSaysSoInsteadOfCheckingForGood() {
        activeTheme = MapTheme.Nature
        sheetStop = SheetStop.Half
        forecast = null
        loading = true
        show()
        compose.onNodeWithText("Checking weather forecast…").assertIsDisplayed()
        compose.onNodeWithText("Checking weather and forest data…").assertIsDisplayed()

        loading = false
        compose.waitForIdle()
        compose.onNodeWithText("No forecast here").assertIsDisplayed()
        compose.onNodeWithText("No weather forecast for this spot. Move the map to see another one.").assertIsDisplayed()
        compose.onNodeWithText("Checking weather forecast…").assertDoesNotExist()
    }

    @Test
    fun tappedForestClearAndOverlaidPlacePageReturnToTheme() {
        activeTheme = MapTheme.Nature
        sheetStop = SheetStop.Half
        forest = ForagingForest(OsmId(OsmType.Relation, 77094), 47.38, 8.58, "Zürichberg", ForestType.Broadleaved)
        show()

        compose.onNodeWithText("Zürichberg").assertIsDisplayed()
        compose.onNodeWithContentDescription("Back to area forecast").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("47.35° N, 8.55° E").assertIsDisplayed()

        placePage =
            PlacePageSlot(
                full = false,
                sheet = { Text("Opened forest place") },
                panel = { Text("Opened forest place") },
            )
        compose.waitForIdle()
        compose.onNodeWithText("Opened forest place").assertIsDisplayed()

        placePage = null
        compose.waitForIdle()
        compose.onNodeWithText("Foraging forecast").assertIsDisplayed()
    }

    @Test
    fun natureThemePhoneLight() {
        activeTheme = MapTheme.Nature
        sheetStop = SheetStop.Half
        pinned = true
        show()
        compose.onNodeWithText("Foraging forecast").assertIsDisplayed()
        captureScreenRoboImage("screenshots/theme-nature-phone-light.png")
    }

    @Test
    @Config(qualifiers = "+night")
    fun natureThemePhoneDark() {
        activeTheme = MapTheme.Nature
        sheetStop = SheetStop.Half
        pinned = true
        show()
        compose.onNodeWithText("Foraging forecast").assertIsDisplayed()
        captureScreenRoboImage("screenshots/theme-nature-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun natureThemeTabletLight() {
        activeTheme = MapTheme.Nature
        pinned = true
        show()
        compose.onNodeWithText("Foraging forecast").assertIsDisplayed()
        captureScreenRoboImage("screenshots/theme-nature-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun natureThemeTabletDark() {
        activeTheme = MapTheme.Nature
        pinned = true
        show()
        compose.onNodeWithText("Foraging forecast").assertIsDisplayed()
        captureScreenRoboImage("screenshots/theme-nature-tablet-dark.png")
    }

    @Test
    fun natureThemeLargeFontPhoneLight() {
        RuntimeEnvironment.setFontScale(2f)
        activeTheme = MapTheme.Nature
        sheetStop = SheetStop.Half
        show()
        compose.onNodeWithText("Nature").assertIsDisplayed()
        captureScreenRoboImage("screenshots/theme-nature-large-font-phone-light.png")
    }
}
