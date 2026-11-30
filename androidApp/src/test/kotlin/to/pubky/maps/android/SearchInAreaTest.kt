package to.pubky.maps.android

import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.printToString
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
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme

/** The results list "In this area" before "Elsewhere", each title a heading TalkBack can jump to. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class SearchInAreaTest {
    @get:Rule
    val compose = createComposeRule()

    private fun cafe(
        name: String,
        id: Long,
        inView: Boolean?,
    ) = SearchResult(
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/$id",
            name = name,
            point = GeoPoint(47.3725, 8.544),
            osm = OsmId(OsmType.Node, id),
            source = PlaceSource.Photon,
            category = "Café",
        ),
        photonRank = 0,
        inView = inView,
    )

    private val picked = ArrayList<String>()

    private fun show(results: List<SearchResult>) {
        val state =
            SearchState(
                mode = SearchMode.Editing,
                query = "cafe",
                resultsQuery = "cafe",
                results = results,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        compose.setContent {
            PubkyMapsTheme {
                SearchList(
                    state,
                    recents = emptyList(),
                    userLocation = null,
                    actions = SearchActions(onSelect = { picked += it.place.title }),
                )
            }
        }
    }

    private val heading = SemanticsMatcher.keyIsDefined(SemanticsProperties.Heading)

    @Test
    fun theAreasResultsComeUnderTheirTitleThenElsewhere() {
        show(listOf(cafe("Café Yucca", 1, inView = true), cafe("Cafe Neumärt", 2, inView = false)))
        compose.onNodeWithText("In this area").assert(heading)
        compose.onNodeWithText("Elsewhere").assert(heading)
        val tree = compose.onRoot(useUnmergedTree = true).printToString()
        val order = listOf("In this area", "Café Yucca", "Elsewhere", "Cafe Neumärt").map { tree.indexOf("'[$it]'") }
        assertTrue("$order in $tree", order.all { it >= 0 } && order == order.sorted())
        compose.onNodeWithText("Cafe Neumärt").performClick()
        assertEquals(listOf("Cafe Neumärt"), picked)
    }

    @Test
    fun aListWhollyInViewHasNoTitles() = assertNoTitles(inView = true)

    @Test
    fun aListSearchedWithoutAViewHasNoTitles() = assertNoTitles(inView = null)

    private fun assertNoTitles(inView: Boolean?) {
        show(listOf(cafe("Café Yucca", 1, inView), cafe("Café Zähringer", 2, inView)))
        compose.onNodeWithText("Café Zähringer").assertExists()
        compose.onNodeWithText("In this area").assertDoesNotExist()
        compose.onNodeWithText("Elsewhere").assertDoesNotExist()
    }
}
