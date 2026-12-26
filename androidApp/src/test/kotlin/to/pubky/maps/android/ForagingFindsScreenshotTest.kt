package to.pubky.maps.android

import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.FORAGING_PICKER_DOT_TAG
import to.pubky.maps.map.ForagingGridPickerUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.NOTICE_CHIP_TAG
import to.pubky.maps.map.PlacePageSlot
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
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.SpeciesForecast
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.time.Instant

/**
 * Roborazzi and interaction tests for S2 Pubky foraging finds (~1 km snapped grid cells) and
 * local-rules gating inside the Foraging forecast sheet.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
@OptIn(ExperimentalRoborazziApi::class)
class ForagingFindsScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var foragingCell by mutableStateOf<ForagingForecast?>(null)
    private var foragingForest by mutableStateOf<ForagingForest?>(null)
    private var foragingFind by mutableStateOf<ForagingFindArea?>(null)
    private var foragingCellFinds by mutableStateOf<List<ForagingFindArea>>(emptyList())
    private var foragingFindsUnreachable by mutableStateOf(false)
    private var retriedFinds = false
    private var sharedFromSheet = false
    private var foragingPicker by mutableStateOf<ForagingGridPickerUi?>(null)
    private var foragingRegion by mutableStateOf<CellRegionLookup?>(null)
    private var mushroomPickingBans by mutableStateOf(true)
    private var openedMushroomPickingBans = 0
    private var foragingNow by mutableStateOf<Instant?>(null)
    private var placePage by mutableStateOf<PlacePageSlot?>(null)
    private var layers by mutableStateOf<MapLayersUi?>(null)
    private var missing by mutableStateOf<Set<ServicePart>>(emptySet())
    private var openedPlace: PlaceRef? = null

    private fun show() {
        compose.setContent {
            PubkyMapsTheme {
                val dark = isSystemInDarkTheme()
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenYou = {},
                    placePage = placePage,
                    layers = layers,
                    missing = missing,
                    foragingCell = foragingCell,
                    foragingForest = foragingForest,
                    foragingFind = foragingFind,
                    foragingCellFinds = foragingCellFinds,
                    foragingFindsUnreachable = foragingFindsUnreachable,
                    onRetryForagingFinds = { retriedFinds = true },
                    onShareForagingFind = { sharedFromSheet = true },
                    foragingPicker = foragingPicker,
                    onOpenForagingPlace = { openedPlace = it },
                    foragingRegion = foragingRegion,
                    mushroomPickingBans = mushroomPickingBans,
                    onOpenMushroomPickingBans = { openedMushroomPickingBans++ },
                    foragingNow = foragingNow,
                    onCloseForagingCell = {
                        foragingCell = null
                        foragingForest = null
                        foragingFind = null
                    },
                ) {
                    Box(
                        Modifier.fillMaxSize().testTag("map-root").background(placeholderMapColor(dark)),
                        contentAlignment = Alignment.Center,
                    ) {
                        Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun cellForecastListsSnappedGridFindsAndOpensPublicGridLink() {
        seedCellWithFinds()
        show()

        compose.onNodeWithText("Pubky finds (~1 km grid)").assertIsDisplayed()
        compose.onNodeWithText("3 Pubky finds in 2 grid cells (~1 km) · Shown to about 1 km.").assertIsDisplayed()
        compose.onNodeWithText("47.36° N, 8.55° E · 2 finds · Chanterelle").assertIsDisplayed()
        compose.onNodeWithText("Share a find (~1 km grid)").assertIsEnabled()

        captureScreenRoboImage("screenshots/foraging-finds-phone-light.png")

        compose.onNodeWithText("47.36° N, 8.55° E · 2 finds · Chanterelle").performClick()
        assertEquals("geo:47.36,8.55", openedPlace?.uri)
        assertEquals(PlaceSource.Map, openedPlace?.source)

        sharedFromSheet = false
        compose.onNodeWithText("Share a find (~1 km grid)").performClick()
        assertEquals(true, sharedFromSheet)
    }

    @Test
    fun pickerStartsOffCentreSquareAndChecksLocalRulesForPickedSquare() {
        foragingCell = null
        foragingForest = null
        foragingFind = null
        val pickedOffCentre = ForagingFindCell(4739, 859)
        foragingPicker =
            ForagingGridPickerUi(
                cell = pickedOffCentre,
                region = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                mushroomPickingBans = true,
                now = Instant.parse("2026-09-15T10:00:00Z"),
                onShareHere = { openedPlace = pickedOffCentre.toPlaceRef() },
                onCancel = { foragingPicker = null },
            )
        show()

        compose.onNodeWithText("Move the map to pick a ~1 km square").assertIsDisplayed()
        compose.onNodeWithText("Foraging area · 47.39° N, 8.59° E").assertIsDisplayed()
        compose.onNodeWithText("~1 km grid square · Shown to about 1 km").assertIsDisplayed()
        compose.onNodeWithText("Share here").assertIsEnabled()
        val mapBounds = compose.onNodeWithTag("map-root").fetchSemanticsNode().boundsInRoot
        val dotBounds = compose.onNodeWithTag(FORAGING_PICKER_DOT_TAG).fetchSemanticsNode().boundsInRoot
        assertEquals(mapBounds.center.x, dotBounds.center.x, 1f)
        assertEquals(mapBounds.center.y, dotBounds.center.y, 1f)
        captureScreenRoboImage("screenshots/foraging-finds-picker-phone-light.png")
        compose.onNodeWithText("Share here").performClick()
        assertEquals("geo:47.39,8.59", openedPlace?.uri)
        assertEquals(PlaceSource.Map, openedPlace?.source)

        foragingPicker =
            ForagingGridPickerUi(
                cell = pickedOffCentre,
                region = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                mushroomPickingBans = true,
                now = Instant.parse("2026-09-05T10:00:00Z"),
                onShareHere = { openedPlace = pickedOffCentre.toPlaceRef() },
                onCancel = { foragingPicker = null },
            )
        compose.waitForIdle()
        compose.onNodeWithText("Share here").assertIsNotEnabled()
        compose.onNodeWithText("Sharing is paused here.", substring = true).assertIsDisplayed()

        foragingPicker = foragingPicker?.copy(mushroomPickingBans = false)
        compose.waitForIdle()
        compose.onNodeWithText("Share here").assertIsEnabled()
        compose.onNodeWithText("Sharing is on although picking is banned today").assertIsDisplayed()
        captureScreenRoboImage("screenshots/foraging-finds-picker-off-phone-light.png")
        compose.onNodeWithText("Change").performClick()
        assertEquals(1, openedMushroomPickingBans)
    }

    @Test
    @Config(qualifiers = "+night")
    fun foragingFindsPickerPhoneDark() {
        val pickedOffCentre = ForagingFindCell(4739, 859)
        foragingPicker =
            ForagingGridPickerUi(
                cell = pickedOffCentre,
                region = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                mushroomPickingBans = true,
                now = Instant.parse("2026-09-15T10:00:00Z"),
                onShareHere = {},
                onCancel = {},
            )
        show()
        captureScreenRoboImage("screenshots/foraging-finds-picker-phone-dark.png")
    }

    @Test
    fun unreachableFindsOffersTryAgainButton() {
        seedCellWithFinds()
        foragingCellFinds = emptyList()
        foragingFindsUnreachable = true
        retriedFinds = false
        show()

        compose.onNodeWithText("Could not load Pubky finds.").assertIsDisplayed()
        compose.onNodeWithText("Try again").performClick()
        assertEquals(true, retriedFinds)
    }

    @Test
    fun forestSheetShareFindTriggersPicker() {
        foragingCell = null
        foragingFind = null
        foragingForest =
            ForagingForest(
                osm = OsmId(OsmType.Relation, 77094),
                lat = 47.3803291,
                lon = 8.5841496,
                name = "Zürichberg",
                leafType = ForestType.Broadleaved,
            )
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        mushroomPickingBans = true
        show()

        sharedFromSheet = false
        compose.onNodeWithText("Share find (~1 km)").assertIsEnabled()
        compose.onNodeWithText("Share find (~1 km)").performClick()
        assertEquals(true, sharedFromSheet)
    }

    @Test
    fun tappedGridFindCellWithoutWeatherOpensGridSummaryAndButton() {
        foragingCell = null
        foragingFind = ForagingFindArea(ForagingFindCell(4736, 855), count = 2, speciesHints = listOf("Chanterelle"))
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        show()

        compose.onNodeWithText("Foraging area · 47.36° N, 8.55° E").assertIsDisplayed()
        compose.onNodeWithText("~1 km grid cell · Shown to about 1 km").assertIsDisplayed()
        compose.onNodeWithText("2 finds").assertIsDisplayed()
        compose.onNodeWithText("Reported here: Chanterelle").assertIsDisplayed()
        compose.onNodeWithText("Open ~1 km grid cell").performClick()
        assertEquals("geo:47.36,8.55", openedPlace?.uri)
    }

    @Test
    @Config(qualifiers = "+night")
    fun foragingFindsPhoneDark() {
        seedCellWithFinds()
        show()
        captureScreenRoboImage("screenshots/foraging-finds-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun foragingFindsTabletLight() {
        seedCellWithFinds()
        show()
        captureScreenRoboImage("screenshots/foraging-finds-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun foragingFindsTabletDark() {
        seedCellWithFinds()
        show()
        captureScreenRoboImage("screenshots/foraging-finds-tablet-dark.png")
    }

    @Test
    fun foragingFindsLargeFontPhoneLight() {
        RuntimeEnvironment.setFontScale(2f)
        seedCellWithFinds()
        show()
        compose.onNodeWithText("Pubky finds (~1 km grid)").assertIsDisplayed()
        captureScreenRoboImage("screenshots/foraging-finds-large-font-phone-light.png")
    }

    @Test
    fun foragingPickerClosesOverlaysAndSuppressesRouteBar() {
        layers = MapLayersUi(choice = MapLayerChoice(MapType.Default, setOf(MapDetail.Foraging), usable = true))
        missing = setOf(ServicePart.Pinakes)
        placePage =
            PlacePageSlot(
                full = false,
                sheet = {},
                panel = {},
                bar = { modifier -> Text("Test route bar", modifier) },
            )
        show()

        // Route bar shows before picker opens, and Missing services panel can open from the chip.
        compose.onNodeWithText("Test route bar").assertIsDisplayed()
        compose.onNodeWithTag(NOTICE_CHIP_TAG, useUnmergedTree = true).performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Some services can't be reached").assertIsDisplayed()

        // Opening the foraging picker dismisses Missing services and suppresses the route bar.
        val picker =
            ForagingGridPickerUi(
                cell = ForagingFindCell(4739, 859),
                region = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich")),
                mushroomPickingBans = true,
                now = Instant.parse("2026-09-15T10:00:00Z"),
                onShareHere = {},
                onCancel = {},
            )
        foragingPicker = picker
        compose.waitForIdle()
        compose.onNodeWithText("Some services can't be reached").assertDoesNotExist()
        compose.onNodeWithText("Test route bar").assertDoesNotExist()

        // Closing the picker leaves Layers closed too even if it had been open before picking.
        foragingPicker = null
        placePage = null
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertIsDisplayed()

        foragingPicker = picker
        compose.waitForIdle()
        foragingPicker = null
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertDoesNotExist()
    }

    private fun seedCellWithFinds() {
        foragingCell =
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
        foragingFind = null
        foragingCellFinds =
            listOf(
                ForagingFindArea(ForagingFindCell(4736, 855), count = 2, speciesHints = listOf("Chanterelle")),
                ForagingFindArea(ForagingFindCell(4734, 853), count = 1),
            )
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        mushroomPickingBans = true
    }
}
