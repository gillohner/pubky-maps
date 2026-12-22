package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PixelMap
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isPopup
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.OpenInApp
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.place.RouteStartChoice
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SHEET_HANDLE
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.write.OwnPlace

/**
 * In dark mode every dropdown menu (`AppDropdownMenu`) has a 1 dp `outlineVariant` edge so it
 * stands out from the sheet, side panel, search page or list behind it instead of blending in at
 * ~1.05:1. Light keeps Material 3's shadow without a border.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36])
class DropdownMenuEdgeTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var scheme: ColorScheme

    private val place =
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/270803095",
            name = "Conditorei Schober",
            point = GeoPoint(47.3722, 8.5446),
            osm = OsmId(OsmType.Node, 270803095),
            source = PlaceSource.Pinakes,
            address = "Napfgasse 4, 8001 Zürich",
            category = "Café",
        )

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = null,
        )

    private val actions =
        PlacePageActions(
            onClose = {},
            onShare = {},
            openIn = listOf(OpenInAction(OpenInApp.GoogleMaps, "Google Maps", "https://www.google.com/maps", null, inBrowser = true)),
            onOpenIn = {},
            onOpenLink = {},
            onLoadMorePosts = {},
            writes =
                PlaceWriteActions(
                    own = OwnPlace.None,
                    viewer = "8pinxsr5ctu1ou5ruzomw4fiz4fe1jybsr6o9dnb8jxcc7bpc3wo",
                    onToggleSave = {},
                    onTag = {},
                    onToggleTag = {},
                    onPost = {},
                    onPhoto = {},
                    onAddToList = {},
                ),
            onDirections = {},
            routeStart = RouteStartChoice(chosen = false, onToggle = {}),
        )

    private fun showSearchAndOpenRemove() {
        compose.setContent {
            PubkyMapsTheme {
                scheme = MaterialTheme.colorScheme
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = isSystemInDarkTheme())
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenSettings = {},
                    search =
                        MapSearch(
                            SearchState(mode = SearchMode.Editing),
                            recents = listOf(RecentSearch("zoo")),
                            userLocation = null,
                            actions = SearchActions(onRemoveRecent = {}),
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        compose.onNodeWithText("zoo").performTouchInput { longClick() }
        compose.onNode(hasText("Remove from recent searches") and hasAnyAncestor(isPopup())).assertExists()
    }

    private fun showPlaceAndOpenMore(phone: Boolean) {
        val page = PlacePageState(place, loading = emptySet())
        var stop by mutableStateOf(SheetStop.Half)
        compose.setContent {
            PubkyMapsTheme {
                scheme = MaterialTheme.colorScheme
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = isSystemInDarkTheme())
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenSettings = {},
                    placePage =
                        PlacePageSlot(
                            full = false,
                            sheet = { frame ->
                                PlaceSheet(page, context, actions, stop, { stop = it }, frame)
                            },
                            panel = { modifier -> PlacePanel(page, context, actions, modifier) },
                        ),
                ) {
                    Box(Modifier.fillMaxSize().background(placeholderMapColor(isSystemInDarkTheme())))
                }
            }
        }
        if (phone) {
            compose.onNodeWithContentDescription(SHEET_HANDLE).assertExists()
        }
        compose.onNode(hasContentDescription("More")).performClick()
        compose.onNode(hasText("Tag") and hasAnyAncestor(isPopup())).assertExists()
    }

    private fun PixelMap.leftEdgeColors(): List<Color> {
        val midY = height / 2
        return (0 until (width / 3)).map { x -> this[x, midY] }
    }

    private fun contrast(
        a: Color,
        b: Color,
    ): Float {
        val (dark, light) = listOf(a.luminance(), b.luminance()).sorted()
        return (light + 0.05f) / (dark + 0.05f)
    }

    private fun Color.closeTo(target: Color): Boolean =
        kotlin.math.abs(red - target.red) < 0.02f &&
            kotlin.math.abs(green - target.green) < 0.02f &&
            kotlin.math.abs(blue - target.blue) < 0.02f &&
            alpha > 0.9f

    private fun assertDarkPopupEdge(
        what: String,
        against: Color,
    ) {
        val borderPixels =
            compose
                .onNode(isPopup())
                .captureToImage()
                .toPixelMap()
                .leftEdgeColors()
                .filter { it.closeTo(scheme.outlineVariant) }
        assertTrue("$what should have an outlineVariant edge pixel in dark mode", borderPixels.isNotEmpty())
        val bestContrast = borderPixels.maxOf { contrast(it, against) }
        assertTrue("$what edge contrast vs $against is $bestContrast, expected >= 1.5", bestContrast >= 1.5f)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun tabletDarkRecentSearchMenuHasAnEdgeAgainstThePanel() {
        showSearchAndOpenRemove()
        assertDarkPopupEdge("tablet recent-search menu", scheme.surfaceContainerLow)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun phoneDarkRecentSearchMenuHasAnEdgeAgainstTheSearchPage() {
        showSearchAndOpenRemove()
        assertDarkPopupEdge("phone recent-search menu", scheme.surfaceContainerHigh)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-night-mdpi")
    fun tabletDarkPlaceMoreMenuHasAnEdgeAgainstThePanel() {
        showPlaceAndOpenMore(phone = false)
        assertDarkPopupEdge("tablet place More menu", scheme.surfaceContainerLow)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp-night-mdpi")
    fun phoneDarkPlaceMoreMenuHasAnEdge() {
        showPlaceAndOpenMore(phone = true)
        assertDarkPopupEdge("phone place More menu", scheme.surfaceContainerLow)
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
    fun tabletLightRecentSearchMenuHasNoOutlineBorder() {
        showSearchAndOpenRemove()
        val edgePixels =
            compose
                .onNode(isPopup())
                .captureToImage()
                .toPixelMap()
                .leftEdgeColors()
        assertFalse(
            "light menu should not draw an outlineVariant border",
            edgePixels.any { it.closeTo(scheme.outlineVariant) },
        )
    }
}
