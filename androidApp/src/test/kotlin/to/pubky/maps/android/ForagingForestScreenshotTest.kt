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
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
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
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingRating
import to.pubky.maps.place.ForagingRegion
import to.pubky.maps.place.ForagingSpecies
import to.pubky.maps.place.ForestSummary
import to.pubky.maps.place.ForestType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.SpeciesForecast
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.time.Instant

/**
 * Roborazzi and interaction tests for woodland leaf-type details (`ForagingForest`) and cell
 * forest summaries inside the Foraging forecast sheet.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
@OptIn(ExperimentalRoborazziApi::class)
class ForagingForestScreenshotTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private var foragingCell by mutableStateOf<ForagingForecast?>(null)
    private var foragingForest by mutableStateOf<ForagingForest?>(null)
    private var foragingForestSummary by mutableStateOf<ForestSummary?>(null)
    private var foragingRegion by mutableStateOf<CellRegionLookup?>(null)
    private var foragingNow by mutableStateOf<Instant?>(null)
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
                    onOpenSettings = {},
                    foragingCell = foragingCell,
                    foragingForest = foragingForest,
                    foragingForestSummary = foragingForestSummary,
                    onOpenForagingPlace = { openedPlace = it },
                    foragingRegion = foragingRegion,
                    followLocalRules = true,
                    foragingNow = foragingNow,
                    onCloseForagingCell = {
                        foragingCell = null
                        foragingForest = null
                    },
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)), contentAlignment = Alignment.Center) {
                        Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
                    }
                }
            }
        }
        compose.waitForIdle()
    }

    @Test
    fun tappedBroadleafForestShowsSpeciesMatchViewPlaceAndOsmCredit() {
        foragingCell = sampleForecast()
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
        show()

        compose.onNodeWithText("Zürichberg").assertIsDisplayed()
        compose.onNodeWithText("Broadleaf forest · 47.38° N, 8.58° E").assertIsDisplayed()
        compose.onNodeWithText("Good · 68 / 100").assertIsDisplayed()
        compose.onNodeWithText("Good · 72 / 100").assertDoesNotExist()
        compose.onNodeWithText("Spruce, pine and beech · Matches broadleaf forest").assertIsDisplayed()
        compose.onNodeWithText("Mixed and conifer moss · Prefers conifer or mixed").assertIsDisplayed()
        compose.onNodeWithText("Open-Meteo (CC BY 4.0)").assertIsDisplayed()
        compose.onNodeWithText("© OpenStreetMap contributors").assertIsDisplayed()
        compose.onNodeWithText("View place").assertIsDisplayed()

        captureScreenRoboImage("screenshots/foraging-forest-phone-light.png")

        compose.onNodeWithText("View place").performClick()
        assertEquals("https://www.openstreetmap.org/relation/77094", openedPlace?.uri)
        assertEquals("Zürichberg", openedPlace?.name)
    }

    @Test
    fun unnamedConiferForestWithoutWeatherOpensWithSeasonAndOsmCredit() {
        foragingCell = null
        foragingForest =
            ForagingForest(
                osm = OsmId(OsmType.Way, 965708024),
                lat = 47.3697593,
                lon = 8.5473506,
                name = null,
                leafType = ForestType.Needleleaved,
            )
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        show()

        compose.onNodeWithText("Conifer forest").assertIsDisplayed()
        compose.onNodeWithText("47.37° N, 8.55° E").assertIsDisplayed()
        compose.onNodeWithText("Conifer").assertIsDisplayed()
        compose.onNodeWithText("Mixed and conifer moss · Matches conifer forest").assertIsDisplayed()
        compose.onNodeWithText("© OpenStreetMap contributors").assertIsDisplayed()
        compose.onNodeWithText("Open-Meteo (CC BY 4.0)").assertDoesNotExist()
    }

    @Test
    fun cellForecastWithLoadedForestSummaryShowsCountsAndMatchNote() {
        foragingCell = sampleForecast()
        foragingForest = null
        foragingForestSummary = ForestSummary(broadleaved = 6, needleleaved = 1, mixed = 3)
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-09-15T10:00:00Z")
        show()

        compose.onNodeWithText("Forests loaded here: 6 broadleaf · 3 mixed · 1 conifer").assertIsDisplayed()
        compose.onNodeWithText("Mixed and conifer moss · Matches forests here").assertIsDisplayed()
        compose.onNodeWithText("© OpenStreetMap contributors").assertIsDisplayed()
    }

    @Test
    fun broadleafForestWithoutMatchingInSeasonSpeciesShowsLeafTypePill() {
        foragingCell =
            sampleForecast().copy(
                inSeason = listOf(SpeciesForecast(ForagingSpecies.Chanterelle, 72, ForagingRating.Good)),
            )
        foragingForest =
            ForagingForest(
                osm = OsmId(OsmType.Relation, 77094),
                lat = 47.3803291,
                lon = 8.5841496,
                name = "Zürichberg",
                leafType = ForestType.Broadleaved,
            )
        foragingRegion = CellRegionLookup.Ready(ForagingRegion("CH", "Switzerland", "Zürich"))
        foragingNow = Instant.parse("2026-06-15T10:00:00Z")
        show()

        compose.onNodeWithText("Broadleaf").assertIsDisplayed()
        compose.onNodeWithText("Good · 72 / 100").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "+night")
    fun foragingForestPhoneDark() {
        seedNamedForest()
        show()
        captureScreenRoboImage("screenshots/foraging-forest-phone-dark.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun foragingForestTabletLight() {
        seedNamedForest()
        show()
        captureScreenRoboImage("screenshots/foraging-forest-tablet-light.png")
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun foragingForestTabletDark() {
        seedNamedForest()
        show()
        captureScreenRoboImage("screenshots/foraging-forest-tablet-dark.png")
    }

    @Test
    fun foragingForestLargeFontPhoneLight() {
        RuntimeEnvironment.setFontScale(2f)
        seedNamedForest()
        show()
        compose.onNodeWithText("Zürichberg").assertIsDisplayed()
        captureScreenRoboImage("screenshots/foraging-forest-large-font-phone-light.png")
    }

    private fun seedNamedForest() {
        foragingCell = sampleForecast()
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
