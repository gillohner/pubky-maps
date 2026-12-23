package to.pubky.maps.android

import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.core.graphics.Insets
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.AreaPickerUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.SEARCH_RESULTS
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTag
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop

/**
 * Layers and My location ride above a peeking or half sheet (place and results) across screen
 * sizes, font scales, orientations and navigation bar insets, and leave only under a full-height
 * sheet, a full-screen page or the area picker.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w412dp-h915dp-notnight-mdpi")
class MapSheetControlsTest {
    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val context =
        PlacePageContext(
            now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
            nowMillis = 1_795_608_000_000,
            timeZone = TimeZone.UTC,
            language = "en",
            distance = "850 m",
        )

    private val page =
        PlacePageState(
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/270803095",
                name = "Conditorei Schober",
                point = GeoPoint(47.3722, 8.5446),
                osm = OsmId(OsmType.Node, 270803095),
                source = PlaceSource.Pinakes,
                address = "Napfgasse 4, 8001 Zürich",
                category = "Café",
            ),
            social =
                PlaceSocial(
                    tags = listOf(PlaceTag("coffee", 5, emptyList(), false), PlaceTag("cake", 4, emptyList(), false)),
                    resourceIds = emptyList(),
                    replyCount = 2,
                    embedCount = 0,
                ),
            people = mapOf("author" to PlacePerson("author", "Anna", null, followed = false)),
            posts =
                List(8) { i ->
                    PlacePost(
                        "pubky://author/pub/social/v1/posts/$i",
                        "author",
                        "note",
                        "Hot chocolate and pastries in the courtyard, worth stopping by on a walk through Niederdorf.",
                        1_795_545_000_000,
                        emptyList(),
                    )
                },
            loading = emptySet(),
        )

    private val actions =
        PlacePageActions(onClose = {}, onShare = {}, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})

    private val results =
        listOf(
            SearchResult(page.place, photonRank = 0, pinakesRank = 0, kind = PlaceKind.Food),
            SearchResult(
                page.place.copy(uri = "https://www.openstreetmap.org/node/2", name = "Café Henrici"),
                photonRank = 1,
                kind = PlaceKind.Food,
            ),
        )

    private var stop by mutableStateOf(SheetStop.Lowest)
    private var showPlace by mutableStateOf(true)
    private var searchState by mutableStateOf(SearchState())
    private var areaPicker by mutableStateOf<AreaPickerUi?>(null)
    private var myLocationTaps = 0

    private fun show(
        fontScale: Float = 1f,
        bottomNavBar: Dp = 0.dp,
        rightNavBar: Dp = 0.dp,
    ) {
        if (fontScale != 1f) RuntimeEnvironment.setFontScale(fontScale)
        compose.setContent {
            PubkyMapsTheme {
                MapScreen(
                    attribution =
                        ServerDefaults.lists
                            .mapStyles(darkTheme = false)
                            .first()
                            .attribution,
                    mapUnavailable = false,
                    onRetryMap = {},
                    onMyLocation = { myLocationTaps++ },
                    onOpenSettings = {},
                    search = MapSearch(searchState, recents = emptyList(), userLocation = null, actions = SearchActions()),
                    layers = MapLayersUi(MapLayerChoice.atStart()),
                    areaPicker = areaPicker,
                    placePage =
                        if (showPlace) {
                            PlacePageSlot(
                                full = stop == SheetStop.Full,
                                sheet = { frame ->
                                    PlaceSheet(
                                        page,
                                        context,
                                        actions,
                                        stop,
                                        { stop = it },
                                        frame,
                                        sheetModifier = Modifier.testTag("sheet"),
                                    )
                                },
                                panel = { modifier -> PlacePanel(page, context, actions, modifier) },
                            )
                        } else {
                            null
                        },
                ) { Box(Modifier.fillMaxSize().background(Color.Gray)) }
            }
        }
        if (bottomNavBar > 0.dp || rightNavBar > 0.dp) {
            val density = compose.activity.resources.displayMetrics.density
            val bottomPx = (bottomNavBar.value * density).toInt()
            val rightPx = (rightNavBar.value * density).toInt()
            val bars =
                WindowInsetsCompat
                    .Builder()
                    .setInsets(WindowInsetsCompat.Type.navigationBars(), Insets.of(0, 0, rightPx, bottomPx))
                    .build()
            ViewCompat.dispatchApplyWindowInsets(
                compose.activity.findViewById<ViewGroup>(android.R.id.content).getChildAt(0),
                bars,
            )
        }
        compose.waitForIdle()
    }

    private fun assertControlsAboveSheet(
        screenWidth: Dp,
        bottomNavBar: Dp = 0.dp,
        barNode: SemanticsNodeInteraction = compose.onNodeWithContentDescription("Settings"),
        sheetNode: SemanticsNodeInteraction = compose.onNodeWithTag("sheet"),
    ) {
        val bar = barNode.getUnclippedBoundsInRoot()
        val layers = compose.onNodeWithContentDescription("Map layers").assertIsDisplayed().getUnclippedBoundsInRoot()
        val myLocation = compose.onNodeWithContentDescription("Show my location").assertIsDisplayed().getUnclippedBoundsInRoot()
        val credits = compose.onNodeWithContentDescription("Map data", substring = true).assertIsDisplayed().getUnclippedBoundsInRoot()
        val sheet = sheetNode.getUnclippedBoundsInRoot()

        assertTrue("Layers ($layers) must sit below the search bar ($bar)", layers.top >= bar.bottom)
        assertTrue("Layers ($layers) must sit above My location ($myLocation)", layers.bottom <= myLocation.top)
        assertTrue("My location ($myLocation) must sit above the sheet ($sheet)", myLocation.bottom <= sheet.top)
        assertTrue("Credits ($credits) must sit above the sheet ($sheet)", credits.bottom <= sheet.top)
        assertTrue("Layers ($layers) inside width $screenWidth", layers.right <= screenWidth)
        if (bottomNavBar > 0.dp) {
            assertTrue(
                "My location ($myLocation) must clear nav bar $bottomNavBar above sheet bottom (${sheet.bottom})",
                myLocation.bottom <= sheet.bottom - bottomNavBar - 48.dp,
            )
        }
    }

    @Test
    fun layersAndMyLocationRideAbovePeekingAndHalfPlaceSheetAndLeaveAtFull() {
        stop = SheetStop.Lowest
        show(bottomNavBar = 24.dp)
        assertControlsAboveSheet(412.dp, bottomNavBar = 24.dp)

        stop = SheetStop.Half
        compose.waitForIdle()
        assertControlsAboveSheet(412.dp, bottomNavBar = 24.dp)
        compose.onNodeWithContentDescription("Show my location").performClick()
        assertTrue(myLocationTaps == 1)
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertIsDisplayed()
        compose.onNodeWithText("Street view").performScrollTo().assertIsDisplayed()

        // Close Map layers and raise sheet to Full: buttons leave.
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        stop = SheetStop.Full
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Map layers").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show my location").assertDoesNotExist()
    }

    @Test
    fun layersAndMyLocationRideAboveResultsSheetAtLowestAndHalf() {
        showPlace = false
        searchState =
            SearchState(
                mode = SearchMode.Results,
                query = "cafe",
                resultsQuery = "cafe",
                results = emptyList(),
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        show(bottomNavBar = 48.dp)
        val resultsSheet = compose.onNode(SemanticsMatcher.expectValue(SemanticsProperties.PaneTitle, SEARCH_RESULTS))
        val back = compose.onNodeWithContentDescription("Back")
        assertControlsAboveSheet(412.dp, bottomNavBar = 48.dp, barNode = back, sheetNode = resultsSheet)

        searchState = searchState.copy(results = results)
        compose.waitForIdle()
        assertControlsAboveSheet(412.dp, bottomNavBar = 48.dp, barNode = back, sheetNode = resultsSheet)

        compose.onNodeWithContentDescription("Map layers").assertIsDisplayed().performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Street view").assertIsDisplayed()
        compose.runOnUiThread { compose.activity.onBackPressedDispatcher.onBackPressed() }
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Show my location").assertIsDisplayed().performClick()
        assertTrue(myLocationTaps == 1)
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-notnight-mdpi")
    fun smallPhoneWithLargeFontAndThreeButtonNavBarShowsLayersAndMyLocationAbovePeekAndHalf() {
        stop = SheetStop.Lowest
        show(fontScale = 2f, bottomNavBar = 48.dp)
        assertControlsAboveSheet(360.dp, bottomNavBar = 48.dp)

        stop = SheetStop.Half
        compose.waitForIdle()
        assertControlsAboveSheet(360.dp, bottomNavBar = 48.dp)
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertIsDisplayed()
        compose.onNodeWithText("Street view").performScrollTo().assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w360dp-h640dp-notnight-mdpi")
    fun smallPhoneWithLargeFontAndGestureNavBarShowsLayersAndMyLocationAbovePeekAndHalf() {
        stop = SheetStop.Lowest
        show(fontScale = 2f, bottomNavBar = 24.dp)
        assertControlsAboveSheet(360.dp, bottomNavBar = 24.dp)

        stop = SheetStop.Half
        compose.waitForIdle()
        assertControlsAboveSheet(360.dp, bottomNavBar = 24.dp)
    }

    @Test
    @Config(qualifiers = "w800dp-h360dp-land-notnight-mdpi")
    fun landscapeWithThreeButtonNavBarShowsLayersAndMyLocationBesidePanel() {
        show(fontScale = 2f, rightNavBar = 48.dp)
        val layers = compose.onNodeWithContentDescription("Map layers").assertIsDisplayed().getUnclippedBoundsInRoot()
        val myLocation = compose.onNodeWithContentDescription("Show my location").assertIsDisplayed().getUnclippedBoundsInRoot()
        val close = compose.onNodeWithContentDescription("Close").assertIsDisplayed().getUnclippedBoundsInRoot()

        assertTrue("Layers ($layers) and My location ($myLocation) clear of 48 dp side bar", myLocation.right <= 800.dp - 48.dp)
        assertTrue("Layers ($layers) above My location ($myLocation)", layers.bottom <= myLocation.top)
        assertTrue("Controls ($layers) beside panel ($close)", layers.left > close.right)
        compose.onNodeWithContentDescription("Map layers").performClick()
        compose.waitForIdle()
        compose.onNodeWithText("Map layers").assertIsDisplayed()
        compose.onNodeWithText("Street view").performScrollTo().assertIsDisplayed()
    }

    @Test
    fun fullScreenSearchAndAreaPickerHideLayersAndMyLocation() {
        showPlace = false
        searchState = SearchState(mode = SearchMode.Editing)
        show()
        compose.onNodeWithContentDescription("Map layers").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show my location").assertDoesNotExist()

        searchState = SearchState()
        areaPicker = AreaPickerUi(fits = true)
        compose.waitForIdle()
        compose.onNodeWithContentDescription("Map layers").assertDoesNotExist()
        compose.onNodeWithContentDescription("Show my location").assertDoesNotExist()
    }
}
