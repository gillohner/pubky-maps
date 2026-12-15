package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.NOTICE_CHIP_TAG
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.PubkyMapsTheme

/** "Search this area" shows on the map once the user moved it with results open, and asks for it. */
@RunWith(RobolectricTestRunner::class)
class SearchThisAreaTest {
    @get:Rule
    val compose = createComposeRule()

    private val cafe =
        SearchResult(
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/1",
                name = "Café Yucca",
                point = GeoPoint(47.374934, 8.5451911),
                osm = OsmId(OsmType.Node, 1),
                source = PlaceSource.Photon,
                category = "Café",
            ),
        )

    private val results =
        SearchState(
            mode = SearchMode.Results,
            query = "cafe",
            resultsQuery = "cafe",
            results = listOf(cafe, cafe.copy(place = cafe.place.copy(uri = "https://www.openstreetmap.org/node/2", name = "CafeBar"))),
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
        )

    private var asked = 0

    private fun show(
        state: SearchState,
        missing: Set<ServicePart> = emptySet(),
        track: PlacePageSlot? = null,
        page: PlacePageSlot? = null,
        mapUnavailable: Boolean = false,
    ) = compose.setContent {
        PubkyMapsTheme {
            MapScreen(
                attribution = emptyList(),
                mapUnavailable = mapUnavailable,
                onRetryMap = {},
                onMyLocation = {},
                onOpenSettings = {},
                missing = missing,
                track = track,
                placePage = page,
                search = MapSearch(state, emptyList(), userLocation = null, actions = SearchActions(onSearchThisArea = { asked++ })),
            ) { Box(Modifier.fillMaxSize()) }
        }
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun afterAMoveThePhoneOffersItAndAsks() = offersAndAsks()

    @Test
    @Config(qualifiers = "w1280dp-h800dp")
    fun afterAMoveTheTabletOffersItBesideItsPanel() {
        offersAndAsks()
        val row = compose.onNodeWithText("CafeBar").getUnclippedBoundsInRoot()
        val button = compose.onNodeWithText("Search this area").getUnclippedBoundsInRoot()
        assertTrue("$button beside the panel's $row", button.left > row.right)
    }

    private fun offersAndAsks() {
        show(results.copy(mapMovedSinceAsked = true))
        compose
            .onNodeWithText("Search this area")
            .assertIsDisplayed()
            .assert(SemanticsMatcher.expectValue(SemanticsProperties.Role, Role.Button))
            .performClick()
        assertEquals(1, asked)
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun beforeAMoveThereIsNone() {
        show(results)
        compose.onNodeWithText("Cafe", substring = true).assertExists()
        compose.onNodeWithText("Search this area").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun notOverATrack() {
        show(
            results.copy(mapMovedSinceAsked = true),
            track =
                PlacePageSlot(full = false, sheet = { _ ->
                    Text("A track's sheet")
                }, panel = {}),
        )
        compose.onNodeWithText("A track's sheet").assertExists()
        compose.onNodeWithText("Search this area").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun notOverAPlacePage() {
        show(
            results.copy(mapMovedSinceAsked = true),
            page = PlacePageSlot(full = false, sheet = { _ -> Text("Café Yucca's page") }, panel = { Text("Café Yucca's page") }),
        )
        compose.onNodeWithText("Café Yucca's page").assertExists()
        compose.onNodeWithText("Search this area").assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun itTakesTheChipsPlaceBeforeAMissingPart() {
        show(results.copy(mapMovedSinceAsked = true), missing = setOf(ServicePart.Pinakes))
        compose.onNodeWithText("Search this area").assertIsDisplayed()
        compose.onNodeWithText(ServicePart.Pinakes.missingText).assertDoesNotExist()
    }

    @Test
    @Config(qualifiers = "w412dp-h915dp")
    fun underTheNoticeThatTheMapCannotLoad8Apart() {
        show(results.copy(mapMovedSinceAsked = true), mapUnavailable = true)
        compose.onNodeWithText("Retry").assertIsDisplayed()
        val (notice, button) =
            compose
                .onAllNodesWithTag(NOTICE_CHIP_TAG, useUnmergedTree = true)
                .fetchSemanticsNodes()
                .map { it.boundsInRoot }
                .sortedBy { it.top }
        val gap = (button.top - notice.bottom) / compose.density.density
        assertEquals("$button 8 dp under $notice", 8f, gap, 1f)
    }
}
