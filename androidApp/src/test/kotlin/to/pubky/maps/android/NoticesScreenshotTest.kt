package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import com.github.takahirom.roborazzi.captureScreenRoboImage
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme

private const val PHONE_LIGHT = "w412dp-h915dp-notnight-mdpi"
private const val PHONE_DARK = "w412dp-h915dp-night-mdpi"
private const val TABLET_LIGHT = "w1280dp-h800dp-notnight-mdpi"
private const val TABLET_DARK = "w1280dp-h800dp-night-mdpi"

/**
 * The notices that need a tap or a state the plain screenshots do not have (phone and tablet, light
 * and dark, the largest font): the list a tap on "Some services can't be reached" opens, and a blank
 * map without a connection, which says the phone has no map of it (on a phone it looks as
 * MapOfflineScreenshotTest's "no map", so only the tablet and the largest font here), and "Search
 * this area" 8 dp under "The map could not load", the one time two chips show. The map is a flat
 * placeholder.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class NoticesScreenshotTest {
    @get:Rule
    val compose = createComposeRule()

    private val synonymBlocked = setOf(ServicePart.Homeserver, ServicePart.Pinakes, ServicePart.StreetPhotos)

    @Composable
    private fun Placeholder() {
        val dark = isSystemInDarkTheme()
        Box(Modifier.fillMaxSize().background(placeholderMapColor(dark)), contentAlignment = Alignment.Center) {
            Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
        }
    }

    private fun show(
        fontScale: Float = 1f,
        missing: Set<ServicePart> = emptySet(),
        mapUnavailable: Boolean = false,
        connected: Boolean = true,
        regions: MapRegionsUi? = null,
        search: SearchState = SearchState(),
    ) {
        compose.setContent {
            PubkyMapsTheme {
                val density = LocalDensity.current
                CompositionLocalProvider(LocalDensity provides Density(density.density, fontScale)) {
                    MapScreen(
                        attribution =
                            ServerDefaults.lists
                                .mapStyles(darkTheme = false)
                                .first()
                                .attribution,
                        mapUnavailable = mapUnavailable,
                        onRetryMap = {},
                        onMyLocation = {},
                        onOpenSettings = {},
                        missing = missing,
                        search = MapSearch(search, recents = emptyList(), userLocation = null, actions = SearchActions()),
                        layers = MapLayersUi(MapLayerChoice.atStart()),
                        controls = MapControlsUi(connected = connected),
                        regions = regions,
                    ) { Placeholder() }
                }
            }
        }
        compose.waitForIdle()
    }

    private fun servicesList(
        name: String,
        fontScale: Float = 1f,
    ) {
        show(fontScale, missing = synonymBlocked)
        compose.onNodeWithText("Some services can't be reached").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun servicesListPhoneLight() = servicesList("map-services-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun servicesListPhoneDark() = servicesList("map-services-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun servicesListTabletLight() = servicesList("map-services-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun servicesListTabletDark() = servicesList("map-services-tablet-dark")

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun servicesListLargeFontPhoneLight() = servicesList("map-services-large-font-phone-light", fontScale = 2f)

    /** The list after a Try again whose parts all failed again. */
    private fun servicesStillMissing(
        name: String,
        fontScale: Float = 1f,
    ) {
        show(fontScale, missing = synonymBlocked)
        compose.onNodeWithText("Some services can't be reached").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Try again").performClick()
        compose.waitForIdle()
        compose.mainClock.advanceTimeBy(1_000)
        compose.onNodeWithText("Still no answer").assertExists()
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun servicesStillMissingPhoneLight() = servicesStillMissing("map-services-no-answer-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun servicesStillMissingPhoneDark() = servicesStillMissing("map-services-no-answer-phone-dark")

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun servicesStillMissingLargeFontPhoneLight() = servicesStillMissing("map-services-no-answer-large-font-phone-light", fontScale = 2f)

    private fun noMapWithoutConnection(
        name: String,
        fontScale: Float = 1f,
    ) {
        show(fontScale, mapUnavailable = true, connected = false, regions = MapRegionsUi(offlineMode = false))
        compose.mainClock.advanceTimeBy(1_000)
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun noMapWithoutConnectionTabletLight() = noMapWithoutConnection("map-unavailable-offline-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun noMapWithoutConnectionTabletDark() = noMapWithoutConnection("map-unavailable-offline-tablet-dark")

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun noMapWithoutConnectionLargeFontPhoneLight() =
        noMapWithoutConnection("map-unavailable-offline-large-font-phone-light", fontScale = 2f)

    private val movedResults =
        SearchState(
            mode = SearchMode.Results,
            query = "cafe",
            resultsQuery = "cafe",
            results =
                listOf(
                    SearchResult(
                        PlaceRef(
                            uri = "https://www.openstreetmap.org/node/1",
                            name = "Café Yucca",
                            point = GeoPoint(47.374934, 8.5451911),
                            osm = OsmId(OsmType.Node, 1),
                            source = PlaceSource.Photon,
                            category = "Café",
                        ),
                    ),
                ),
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            mapMovedSinceAsked = true,
        )

    private fun searchThisAreaUnderFailedMap(name: String) {
        show(mapUnavailable = true, search = movedResults)
        compose.mainClock.advanceTimeBy(1_000)
        captureScreenRoboImage("screenshots/$name.png")
    }

    @Test
    @Config(qualifiers = PHONE_LIGHT)
    fun searchThisAreaUnderFailedMapPhoneLight() = searchThisAreaUnderFailedMap("map-unavailable-search-this-area-phone-light")

    @Test
    @Config(qualifiers = PHONE_DARK)
    fun searchThisAreaUnderFailedMapPhoneDark() = searchThisAreaUnderFailedMap("map-unavailable-search-this-area-phone-dark")

    @Test
    @Config(qualifiers = TABLET_LIGHT)
    fun searchThisAreaUnderFailedMapTabletLight() = searchThisAreaUnderFailedMap("map-unavailable-search-this-area-tablet-light")

    @Test
    @Config(qualifiers = TABLET_DARK)
    fun searchThisAreaUnderFailedMapTabletDark() = searchThisAreaUnderFailedMap("map-unavailable-search-this-area-tablet-dark")
}
