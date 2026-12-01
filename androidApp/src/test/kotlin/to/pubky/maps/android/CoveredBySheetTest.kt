package to.pubky.maps.android

import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Text
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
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

/**
 * A phone's sheet at its top stop covers the map's notices under the search bar and the "Search this
 * area" pill: TalkBack does not read them there (as it reads nothing else the sheet covers), and reads
 * them again once the sheet comes down.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class CoveredBySheetTest {
    @get:Rule
    val compose = createComposeRule()

    private var hostView: View? = null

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
            results = listOf(cafe),
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
            mapMovedSinceAsked = true,
        )

    private val notices = listOf("Can't reach Pinakes", "The map could not load")

    private fun show(page: MutableState<PlacePageSlot?> = mutableStateOf(null)) =
        compose.setContent {
            hostView = LocalView.current
            PubkyMapsTheme {
                MapScreen(
                    attribution = emptyList(),
                    mapUnavailable = true,
                    onRetryMap = {},
                    onMyLocation = {},
                    onOpenSettings = {},
                    missing = setOf(ServicePart.Pinakes),
                    placePage = page.value,
                    search = MapSearch(results, emptyList(), userLocation = null, actions = SearchActions()),
                ) { Box(Modifier.fillMaxSize()) }
            }
        }

    /** Whether TalkBack would read the node with [text] (false also when it is not in TalkBack's tree at all). */
    private fun readByTalkBack(text: String): Boolean {
        val provider = checkNotNull(hostView?.accessibilityNodeProvider)
        val node = compose.onNodeWithText(text, substring = true, useUnmergedTree = true).fetchSemanticsNode()
        return provider.createAccessibilityNodeInfo(node.id)?.isVisibleToUser == true
    }

    private fun stepResults(from: String) {
        compose.onNodeWithContentDescription("Results list, $from").performClick()
        compose.waitForIdle()
    }

    @Test
    fun theResultsSheetAtItsTopHidesTheNoticesAndThePillFromTalkBack() {
        show()
        val read = notices + "Search this area"
        assertEquals("at half", read.map { true }, read.map(::readByTalkBack))
        stepResults(from = "half")
        compose.onNodeWithContentDescription("Results list, full").assertExists()
        assertEquals("at the top", read.map { false }, read.map(::readByTalkBack))
        stepResults(from = "full")
        assertEquals("back at half", read.map { true }, read.map(::readByTalkBack))
    }

    @Test
    fun thePlaceSheetAtItsTopHidesTheNoticesFromTalkBack() {
        val page = mutableStateOf<PlacePageSlot?>(slot(full = false))
        show(page)
        assertEquals("below the top", notices.map { true }, notices.map(::readByTalkBack))
        page.value = slot(full = true)
        compose.waitForIdle()
        assertEquals("at the top", notices.map { false }, notices.map(::readByTalkBack))
    }

    private fun slot(full: Boolean) =
        PlacePageSlot(full = full, sheet = { _, _ -> Text("Café Yucca's page") }, panel = { Text("Café Yucca's page") })
}
