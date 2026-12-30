package to.pubky.maps.android

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.junit4.v2.createComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.Density
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.search.EventTime
import to.pubky.maps.search.PinakesPlace
import to.pubky.maps.search.PinakesTagFacet
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchRanking
import to.pubky.maps.search.SearchReach
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SearchTypeFilter
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.PubkyMapsTheme
import kotlin.time.Instant

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w412dp-h915dp")
class SearchTagsUiTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun tagSearchListShowsPlacesAndUpcomingEventsAndUnreachableLine() {
        val view = GeoBox(west = 8.53, south = 47.365, east = 8.55, north = 47.38)
        val area = SearchArea(centre = GeoPoint(47.375, 8.54), zoom = 14.0, halfDiagonalMeters = 1500.0, view = view)
        val cards =
            listOf(
                PinakesPlace(
                    uri = "https://www.openstreetmap.org/node/270803095",
                    name = "Conditorei schober",
                    point = GeoPoint(47.37087, 8.54182),
                    type = "CafeOrCoffeeShop",
                    osm = OsmId(OsmType.Node, 270803095),
                    collections = 3,
                    rank = 0,
                    typePath = listOf("Thing", "Place", "CafeOrCoffeeShop"),
                ),
                PinakesPlace(
                    uri = "https://events.example/cupping",
                    name = "Coffee Cupping",
                    point = GeoPoint(47.372, 8.543),
                    type = "Event",
                    osm = null,
                    collections = 1,
                    rank = 1,
                    typePath = listOf("Thing", "Event"),
                    event = EventTime(Instant.parse("2026-12-23T18:00:00Z"), Instant.parse("2026-12-23T20:00:00Z"), "Meetup"),
                ),
            )
        val clock = PlaceClock(Instant.parse("2026-12-22T12:00:00Z"), TimeZone.of("Europe/Zurich"))
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "#coffee",
                resultsQuery = "#coffee",
                results = SearchRanking.rank("#coffee", area, emptyList(), cards),
                pinakes = SourceState.Answered,
                resultsViewKnown = true,
            )
        compose.setContent {
            PubkyMapsTheme {
                SearchList(state, recents = emptyList(), userLocation = area.centre, actions = SearchActions(), now = clock)
            }
        }
        compose.onNodeWithText("Conditorei schober").assertIsDisplayed()
        compose.onNodeWithText("Coffee Cupping").assertIsDisplayed()
        compose.onNodeWithText("Tomorrow, 19:00–21:00", substring = true).assertIsDisplayed()
        compose.onNodeWithText("Meetup").assertIsDisplayed()
    }

    @Test
    fun tagSearchWithoutPinakesOrWithNoResultsShowsItsOwnLine() {
        val unreachable =
            SearchState(
                mode = SearchMode.Results,
                query = "#coffee",
                resultsQuery = "#coffee",
                pinakes = SourceState.Unreachable,
            )
        compose.setContent {
            PubkyMapsTheme {
                SearchList(
                    unreachable,
                    recents = emptyList(),
                    userLocation = null,
                    actions = SearchActions(),
                    reach = SearchReach.NoConnection,
                )
            }
        }
        compose.onNodeWithText("Pubky tags need a connection. Check your connection.").assertIsDisplayed()
    }

    @Test
    fun tagSearchWithNothingInAreaShowsAreaMessage() {
        val empty =
            SearchState(
                mode = SearchMode.Results,
                query = "#coffee",
                resultsQuery = "#coffee",
                pinakes = SourceState.Answered,
                resultsViewKnown = true,
                scope = SearchScope.ThisArea,
            )
        compose.setContent {
            PubkyMapsTheme {
                SearchList(empty, recents = emptyList(), userLocation = null, actions = SearchActions())
            }
        }
        compose.onNodeWithText("Nothing in this area matches “#coffee”").assertIsDisplayed()
    }

    @Test
    fun filterChipsShowTypeAndTagChipsAndInvokeCallbacks() {
        val view = GeoBox(west = 8.53, south = 47.365, east = 8.55, north = 47.38)
        val area = SearchArea(centre = GeoPoint(47.375, 8.54), zoom = 14.0, halfDiagonalMeters = 1500.0, view = view)
        val cards =
            listOf(
                PinakesPlace(
                    uri = "https://www.openstreetmap.org/node/270803095",
                    name = "Conditorei schober",
                    point = GeoPoint(47.37087, 8.54182),
                    type = "CafeOrCoffeeShop",
                    osm = OsmId(OsmType.Node, 270803095),
                    collections = 3,
                    rank = 0,
                    typePath = listOf("Thing", "Place", "CafeOrCoffeeShop"),
                ),
                PinakesPlace(
                    uri = "https://events.example/cupping",
                    name = "Coffee Cupping",
                    point = GeoPoint(47.372, 8.543),
                    type = "Event",
                    osm = null,
                    collections = 1,
                    rank = 1,
                    typePath = listOf("Thing", "Event"),
                    event = EventTime(Instant.parse("2026-12-23T18:00:00Z"), Instant.parse("2026-12-23T20:00:00Z"), "Meetup"),
                ),
            )
        val pickedTypes = ArrayList<SearchTypeFilter?>()
        val toggledTags = ArrayList<String>()
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "#coffee",
                resultsQuery = "#coffee",
                results = SearchRanking.rank("#coffee", area, emptyList(), cards),
                pinakes = SourceState.Answered,
                resultsViewKnown = true,
                filters = SearchFilters(tags = listOf("brunch")),
                tagFacets = listOf(PinakesTagFacet("coffee", 2), PinakesTagFacet("brunch", 1), PinakesTagFacet("cake", 1)),
            )
        compose.setContent {
            PubkyMapsTheme {
                SearchList(
                    state,
                    recents = emptyList(),
                    userLocation = area.centre,
                    actions =
                        SearchActions(
                            onTypeFilterChange = { pickedTypes += it },
                            onToggleTagFilter = { toggledTags += it },
                        ),
                )
            }
        }
        compose.onNodeWithText("Places").assertIsNotSelected().performClick()
        compose.onNodeWithText("Events").assertIsNotSelected().performClick()
        compose.onNodeWithText("#brunch").assertIsSelected().performClick()
        compose.onNodeWithText("#cake").assertIsNotSelected().performClick()
        assertEquals(listOf(SearchTypeFilter.Places, SearchTypeFilter.Events), pickedTypes)
        assertEquals(listOf("brunch", "cake"), toggledTags)
    }

    @Test
    fun filterChipsKeepFirstResultInViewAtLargeFont() {
        val view = GeoBox(west = 8.53, south = 47.365, east = 8.55, north = 47.38)
        val area = SearchArea(centre = GeoPoint(47.375, 8.54), zoom = 14.0, halfDiagonalMeters = 1500.0, view = view)
        val cards =
            listOf(
                PinakesPlace(
                    uri = "https://www.openstreetmap.org/node/270803095",
                    name = "Conditorei schober",
                    point = GeoPoint(47.37087, 8.54182),
                    type = "CafeOrCoffeeShop",
                    osm = OsmId(OsmType.Node, 270803095),
                    collections = 3,
                    rank = 0,
                    typePath = listOf("Thing", "Place", "CafeOrCoffeeShop"),
                ),
                PinakesPlace(
                    uri = "https://events.example/cupping",
                    name = "Coffee Cupping",
                    point = GeoPoint(47.372, 8.543),
                    type = "Event",
                    osm = null,
                    collections = 1,
                    rank = 1,
                    typePath = listOf("Thing", "Event"),
                    event = EventTime(Instant.parse("2026-12-23T18:00:00Z"), Instant.parse("2026-12-23T20:00:00Z"), "Meetup"),
                ),
            )
        val state =
            SearchState(
                mode = SearchMode.Results,
                query = "#coffee",
                resultsQuery = "#coffee",
                results = SearchRanking.rank("#coffee", area, emptyList(), cards),
                pinakes = SourceState.Answered,
                resultsViewKnown = true,
                tagFacets = listOf(PinakesTagFacet("brunch", 1), PinakesTagFacet("cake", 1), PinakesTagFacet("zurich", 1)),
            )
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                PubkyMapsTheme {
                    SearchList(state, recents = emptyList(), userLocation = area.centre, actions = SearchActions())
                }
            }
        }
        compose.onNodeWithText("Places").assertIsDisplayed()
        compose.onNodeWithText("Conditorei schober").assertIsDisplayed()
    }
}
