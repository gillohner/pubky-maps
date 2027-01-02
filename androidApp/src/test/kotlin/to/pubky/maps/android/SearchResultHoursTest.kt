package to.pubky.maps.android

import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.place.placeTimeZone
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme

/** A search result with kept opening hours says whether it is open now under its kind and address. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class SearchResultHoursTest {
    @get:Rule
    val compose = createComposeRule()

    private fun result(
        name: String,
        id: Long,
        hours: String?,
        point: GeoPoint = GeoPoint(47.3702, 8.5479),
        category: String = "Museum",
    ) = SearchResult(
        PlaceRef(
            uri = "https://www.openstreetmap.org/node/$id",
            name = name,
            point = point,
            osm = OsmId(OsmType.Node, id),
            source = PlaceSource.Photon,
            category = category,
            address = "Heimplatz 1, 8001 Zürich",
        ),
        photonRank = 0,
        openingHours = hours,
    )

    private val results =
        listOf(
            result("Kunsthaus", 1, "Tu-Su 10:00-18:00"),
            result("Kunsthaus Bar", 2, "Mo-Sa 17:00-24:00"),
            result("Kunsthaus Shop", 3, "24/7"),
            // Hours the app cannot work out (sunset) and a place with none say nothing.
            result("Kunsthaus Garden", 4, "sunrise-sunset"),
            result("Kunsthaus Stop", 5, null),
        )

    private fun show(now: PlaceClock?) {
        val state =
            SearchState(
                mode = SearchMode.Editing,
                query = "kunsthaus",
                resultsQuery = "kunsthaus",
                results = results,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        compose.setContent {
            PubkyMapsTheme { SearchList(state, recents = emptyList(), userLocation = null, actions = SearchActions(), now = now) }
        }
    }

    @Test
    fun eachRowSaysWhetherItIsOpenNow() {
        show(now = zurichClock(LocalDateTime(2026, 11, 25, 12, 0)))
        compose.onNodeWithText("Museum\u00A0· Open\u00A0· Closes 18:00").assertExists()
        compose.onNodeWithText("Museum\u00A0· Closed\u00A0· Opens 17:00").assertExists()
        compose.onNodeWithText("Museum\u00A0· Open 24 hours").assertExists()
        // The three above ("Opens 17:00" too): the garden and the stop add none.
        assertEquals(3, compose.onAllNodesWithText("Open", substring = true).fetchSemanticsNodes().size)
        assertEquals(1, compose.onAllNodesWithText("Closed", substring = true).fetchSemanticsNodes().size)
    }

    @Test
    fun eachRowIsJudgedAtItsPlacesTimeNotThePhones() {
        // 06:00 on a phone set to New York is 12:00 at the Kunsthaus: the museum is open, the bar not yet.
        val newYork = TimeZone.of("America/New_York")
        show(now = PlaceClock(LocalDateTime(2026, 11, 25, 6, 0).toInstant(newYork), newYork))
        compose.onNodeWithText("Museum\u00A0· Open\u00A0· Closes 18:00").assertExists()
        compose.onNodeWithText("Museum\u00A0· Closed\u00A0· Opens 17:00").assertExists()
    }

    @Test
    fun worldwidePlacesAreJudgedAtTheirOwnZoneFromAZurichPhone() {
        runBlocking { PlaceTimeZones.ensureLoaded(Dispatchers.Unconfined) }
        assertEquals(TimeZone.of("Asia/Tokyo"), placeTimeZone(GeoPoint(35.6762, 139.6503)))
        // 15:00 in Zürich on Wednesday 2026-11-25 is 09:00 in New York and 23:00 in Tokyo.
        val zurich = TimeZone.of("Europe/Zurich")
        val worldwide =
            listOf(
                result("NY Café", 10, "Mo-Fr 08:30-17:00", point = GeoPoint(40.7128, -74.0060), category = "Café"),
                result("Tokyo Bakery", 11, "Mo-Fr 08:00-20:00", point = GeoPoint(35.6762, 139.6503), category = "Bakery"),
            )
        val state =
            SearchState(
                mode = SearchMode.Editing,
                query = "shop",
                resultsQuery = "shop",
                results = worldwide,
                photon = SourceState.Answered,
                pinakes = SourceState.Answered,
            )
        compose.setContent {
            PubkyMapsTheme {
                SearchList(
                    state,
                    recents = emptyList(),
                    userLocation = null,
                    actions = SearchActions(),
                    now = PlaceClock(LocalDateTime(2026, 11, 25, 15, 0).toInstant(zurich), zurich),
                )
            }
        }
        compose.onNodeWithText("Café\u00A0· Open\u00A0· Closes 17:00").assertExists()
        compose.onNodeWithText("Bakery\u00A0· Closed\u00A0· Opens Thu 08:00").assertExists()
    }

    @Test
    fun withoutTheTimeRowsShowNoHours() {
        show(now = null)
        compose.onNodeWithText("Kunsthaus Bar").assertExists()
        assertEquals(0, compose.onAllNodesWithText("Open", substring = true).fetchSemanticsNodes().size)
        assertEquals(0, compose.onAllNodesWithText("Closed", substring = true).fetchSemanticsNodes().size)
    }
}
