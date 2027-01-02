package to.pubky.maps.android

import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToNode
import com.github.takahirom.roborazzi.ExperimentalRoborazziApi
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.AppInfo
import to.pubky.maps.AppTheme
import to.pubky.maps.config.AppSettings
import to.pubky.maps.config.DistanceChoice
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.GuidanceBanner
import to.pubky.maps.routing.GuidanceBar
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStep
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.Turn
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.settings.SettingsScreen
import to.pubky.maps.tracks.Climb
import to.pubky.maps.tracks.ElevationProfile
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.TrackPanel
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.currentDistanceUnit

private const val DISTANCE_PHONE = "w412dp-h915dp"
private const val DISTANCE_TABLET = "w1280dp-h800dp"

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@OptIn(ExperimentalRoborazziApi::class)
class DistanceSettingTest {
    @get:Rule
    val compose = createComposeRule()

    private fun showDistanceDialog(
        settings: AppSettings = AppSettings(),
        phoneUnit: DistanceUnit = DistanceUnit.Kilometres,
        onSelect: (DistanceChoice) -> Unit = {},
    ) {
        compose.setContent {
            AppTheme(settings, onDarkChange = {}) {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = settings,
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onDistanceChange = onSelect,
                    phoneDistanceUnit = phoneUnit,
                    onOpenLicences = {},
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Distance"))
        compose.onNodeWithText("Distance").performClick()
        compose.onNode(hasText("Automatic") and isSelectable()).assertExists()
    }

    private fun distanceDialogShot(
        name: String,
        phoneUnit: DistanceUnit = DistanceUnit.Kilometres,
    ) {
        showDistanceDialog(phoneUnit = phoneUnit)
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = "$DISTANCE_PHONE-notnight-mdpi")
    fun distanceDialogPhoneLight() = distanceDialogShot("settings-distance-phone-light")

    @Test
    @Config(qualifiers = "$DISTANCE_PHONE-night-mdpi")
    fun distanceDialogPhoneDark() = distanceDialogShot("settings-distance-phone-dark")

    @Test
    @Config(qualifiers = "$DISTANCE_TABLET-notnight-mdpi")
    fun distanceDialogTabletLight() = distanceDialogShot("settings-distance-tablet-light")

    @Test
    @Config(qualifiers = "$DISTANCE_TABLET-night-mdpi")
    fun distanceDialogTabletDark() = distanceDialogShot("settings-distance-tablet-dark")

    @Test
    @Config(qualifiers = "$DISTANCE_PHONE-notnight-mdpi", fontScale = 2f)
    fun distanceDialogLargeFontPhoneLight() = distanceDialogShot("settings-distance-large-font-phone-light")

    @Test
    @Config(qualifiers = "$DISTANCE_PHONE-notnight-mdpi")
    fun selectingDistanceChoiceUpdatesRowAndSummary() {
        var current by mutableStateOf(AppSettings())
        compose.setContent {
            AppTheme(current, onDarkChange = {}) {
                SettingsScreen(
                    appInfo = AppInfo(versionName = "0.1.0-edge.11", versionCode = 1_000_011),
                    settings = current,
                    onOpenServers = {},
                    onOpenStoredOnline = {},
                    onOpenOpenIn = {},
                    onThemeChange = {},
                    onDistanceChange = { chosen -> current = current.copy(distance = chosen) },
                    phoneDistanceUnit = DistanceUnit.MilesFeet,
                    onOpenLicences = {},
                    onBack = {},
                )
            }
        }
        compose.onNode(hasScrollAction()).performScrollToNode(hasText("Distance"))
        compose.onNodeWithText("Automatic (Miles, feet)").assertIsDisplayed()
        compose.onNodeWithText("Distance").performClick()
        compose.onNodeWithText("From the phone's region (Miles, feet)").assertIsDisplayed()
        compose.onNode(hasText("Miles") and isSelectable()).performClick()
        compose.waitForIdle()
        assertEquals(DistanceChoice.Miles, current.distance)
        compose.onNodeWithText("Miles").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "en-rUS-$DISTANCE_PHONE-notnight-mdpi")
    fun automaticUsesUsRegionAndExplicitOverrideUpdatesCompositionLocal() {
        var active: DistanceUnit? = null
        var choice by mutableStateOf(DistanceChoice.Automatic)
        compose.setContent {
            AppTheme(AppSettings(distance = choice), onDarkChange = {}) {
                active = currentDistanceUnit
            }
        }
        compose.waitForIdle()
        assertEquals(DistanceUnit.MilesFeet, active)

        choice = DistanceChoice.Kilometres
        compose.waitForIdle()
        assertEquals(DistanceUnit.Kilometres, active)
    }

    @Test
    @Config(qualifiers = "$DISTANCE_PHONE-notnight-mdpi")
    fun searchRouteGuidanceAndTrackRenderMilesAndFeetWhenMilesFeetActive() {
        val route =
            Route(
                points = listOf(GeoPoint(40.758, -73.985), GeoPoint(40.761, -73.978)),
                seconds = 300.0,
                meters = 1_609.344,
                steps =
                    listOf(
                        RouteStep("Turn right onto 5th Ave.", Turn.Right, 152.0, GeoPoint(40.758, -73.985), 0, 30.0),
                        RouteStep("You have arrived.", Turn.Arrive, 0.0, GeoPoint(40.761, -73.978), 1, 0.0),
                    ),
            )
        val directions =
            Directions(
                placeUri = "https://www.openstreetmap.org/node/1",
                place = GeoPoint(40.761, -73.978),
                mode = TravelMode.Car,
                position = GeoPoint(40.758, -73.985),
                status = RouteStatus.Found(route, "https://valhalla.test"),
                guiding = true,
                progress =
                    RouteProgress(
                        segment = 0,
                        along = 0.0,
                        offBy = 0.0,
                        offRoute = false,
                        arrived = false,
                        nextStep = 0,
                        toNextStep = 100.0,
                        metersLeft = 1_609.344,
                        secondsLeft = 300.0,
                        ahead = 0.0,
                    ),
            )
        val result =
            SearchResult(
                PlaceRef(
                    uri = "https://www.openstreetmap.org/node/2",
                    source = PlaceSource.Photon,
                    point = GeoPoint(40.765, -73.985),
                    name = "Joe's Coffee",
                    category = "Café",
                    osm = OsmId(OsmType.Node, 2),
                ),
            )
        val track =
            OpenTrack(
                track =
                    Track(
                        name = "Central Park",
                        lines = listOf(listOf(GeoPoint(40.768, -73.981), GeoPoint(40.782, -73.971))),
                        climb = Climb(up = 100.0, down = 50.0),
                        profile = ElevationProfile(listOf(100.0, 200.0), lowest = 100.0, highest = 200.0),
                    ),
                title = "Central Park",
                openedAt = 1,
            )

        compose.setContent {
            PubkyMapsTheme(distanceUnit = DistanceUnit.MilesFeet) {
                Column {
                    SearchList(
                        state = SearchState(query = "coffee", results = listOf(result)),
                        recents = emptyList(),
                        userLocation = GeoPoint(40.758, -73.985),
                        actions = SearchActions(),
                        grid = false,
                    )
                    GuidanceBanner(
                        GuidanceUi(directions, "MoMA", "10:15", following = true, onRecenter = {}, onRouteAgain = {}, onEnd = {}),
                    )
                    GuidanceBar(GuidanceUi(directions, "MoMA", "10:15", following = true, onRecenter = {}, onRouteAgain = {}, onEnd = {}))
                    TrackPanel(track, onClose = {})
                }
            }
        }
        compose.onNodeWithText("Café\u00A0· 0.5\u00A0mi").assertExists()
        compose.onNodeWithText("330 ft").assertExists()
        compose.onNodeWithText("5\u00A0min\u00A0· 1\u00A0mi").assertExists()
        compose.onNodeWithContentDescription("Track, 1.1 mi, 328 ft up, 164 ft down").assertExists()
        compose.onNodeWithContentDescription("Elevation profile, lowest 328 ft, highest 656 ft").assertExists()
        compose.onNodeWithText("656\u00A0ft", useUnmergedTree = true).assertExists()
        compose.onNodeWithText("328\u00A0ft", useUnmergedTree = true).assertExists()
    }
}
