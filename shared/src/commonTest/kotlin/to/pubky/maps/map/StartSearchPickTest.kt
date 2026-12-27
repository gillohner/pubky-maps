package to.pubky.maps.map

import androidx.compose.runtime.saveable.SaverScope
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.InMemoryRecentSearchStore
import to.pubky.maps.search.PhotonPlace
import to.pubky.maps.search.PinakesAnswer
import to.pubky.maps.search.PlaceSearch
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchFilters
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SourceAnswer
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** A place picked in the route panel's search for an end is the route's start (or its place), and the search closes. */
class StartSearchPickTest {
    private val kunsthaus = GeoPoint(47.3702, 8.5486)
    private val area = SearchArea(GeoPoint(47.37, 8.54), zoom = 14.0, halfDiagonalMeters = 2_000.0)
    private val station =
        PlaceRef("osm:node/3000000", "Zürich HB", GeoPoint(47.378, 8.540), OsmId(OsmType.Node, 3_000_000), PlaceSource.Photon)

    /** No source is asked: the picks here are recent places. */
    private val noSearch =
        object : PlaceSearch {
            override suspend fun photon(
                query: String,
                area: SearchArea,
                within: GeoBox?,
            ): SourceAnswer<List<PhotonPlace>> = SourceAnswer.Unreachable

            override suspend fun pinakes(
                query: String,
                area: SearchArea,
                viewer: String?,
                within: GeoBox?,
                filters: SearchFilters,
            ): SourceAnswer<PinakesAnswer> = SourceAnswer.Unreachable
        }

    private class FakeRouting : Routing {
        val asked = ArrayList<Pair<GeoPoint, GeoPoint>>()

        override suspend fun route(
            points: List<GeoPoint>,
            mode: TravelMode,
        ): RouteAnswer {
            asked += points.first() to points.last()
            return RouteAnswer.Found(Route(points, 600.0, 900.0), "s")
        }
    }

    private fun TestScope.search(recents: InMemoryRecentSearchStore = InMemoryRecentSearchStore()) =
        SearchController(noSearch, recents, this)

    @Test
    fun aPickedPlaceIsTheStartOfTheOpenDirectionsAndTheSearchCloses() =
        runTest {
            val routing = FakeRouting()
            val directions = DirectionsController(routing, this)
            directions.start("osm:node/1", kunsthaus, null)
            val recents = InMemoryRecentSearchStore()
            val start = search(recents)
            start.startEditing()
            // Nothing picked yet: the page stays.
            assertFalse(takeStartPick(start, directions))
            start.selectRecent(RecentSearch("hb", station), area)
            assertTrue(takeStartPick(start, directions))
            assertEquals(SearchMode.Idle, start.state.value.mode)
            assertEquals(RouteStart(station.uri, station.point!!, "Zürich HB", station.osm), directions.directions.value?.from)
            advanceUntilIdle()
            assertEquals(listOf(station.point!! to kunsthaus), routing.asked)
            // The start is a recent search again, first.
            assertEquals(
                station,
                recents.entries.value
                    .first()
                    .place,
            )
        }

    @Test
    fun aPickForThePlacesOwnEndGoesToThePlaceAndLeavesTheStartAsItWas() =
        runTest {
            val routing = FakeRouting()
            val directions = DirectionsController(routing, this)
            directions.start("osm:node/1", kunsthaus, null)
            val start = search()
            start.startEditing()
            val picked = mutableListOf<String>()
            start.selectRecent(RecentSearch("hb", station), area)
            assertTrue(takeStartPick(start, directions) { picked += it.place.uri })
            assertEquals(listOf(station.uri), picked)
            assertEquals(SearchMode.Idle, start.state.value.mode)
            // The open directions are the caller's to change: no start was chosen, no route asked.
            assertNull(directions.directions.value?.from)
            assertNull(directions.chosenStart.value)
            advanceUntilIdle()
            assertEquals(emptyList(), routing.asked)
        }

    @Test
    fun theSearchSaysWhichEndOfTheRouteItPicks() =
        runTest {
            val directions = DirectionsController(FakeRouting(), this)
            directions.start("osm:node/1", kunsthaus, GeoPoint(47.3779, 8.5403))
            advanceUntilIdle()
            val to = directions.directions.value!!
            // To the place: the other end is the start, the place the destination.
            assertEquals("Choose start", endSearchHint(RouteEndChoice.Other, to))
            assertEquals("Choose destination", endSearchHint(RouteEndChoice.Place, to))
            // Swapped, the route starts at the place.
            val back = to.copy(reversed = true)
            assertEquals("Choose destination", endSearchHint(RouteEndChoice.Other, back))
            assertEquals("Choose start", endSearchHint(RouteEndChoice.Place, back))
        }

    @Test
    fun aPickWithNoPointGoesBackToTheList() =
        runTest {
            val directions = DirectionsController(FakeRouting(), this)
            directions.start("osm:node/1", kunsthaus, null)
            val start = search()
            val page = PlaceRef("https://example.invalid/", "A page", null, osm = null, source = PlaceSource.Pinakes)
            start.selectRecent(RecentSearch("a page", page), area)
            assertFalse(takeStartPick(start, directions))
            assertEquals(SearchMode.Editing, start.state.value.mode)
            assertNull(directions.directions.value?.from)
        }

    @Test
    fun theStartSearchClosesWithItsDirectionsAndWhenTheyGuide() =
        runTest {
            val directions = DirectionsController(FakeRouting(), this)
            directions.start("osm:node/1", kunsthaus, GeoPoint(47.3779, 8.5403))
            advanceUntilIdle()
            val open = directions.directions.value
            val start = search()
            start.startEditing()
            assertTrue(startSearchShown(choosing = true, open))
            assertFalse(startSearchShown(choosing = false, open))
            // Still shown: nothing to close.
            assertFalse(closeLeftStartSearch(choosing = true, open, start))
            assertEquals(SearchMode.Editing, start.state.value.mode)
            // Guiding, or the directions closed (another place): the page closes with its search.
            assertFalse(startSearchShown(choosing = true, open?.copy(guiding = true)))
            assertTrue(closeLeftStartSearch(choosing = true, open?.copy(guiding = true), start))
            assertEquals(SearchMode.Idle, start.state.value.mode)
            start.startEditing()
            assertTrue(closeLeftStartSearch(choosing = true, null, start))
            assertEquals(SearchMode.Idle, start.state.value.mode)
            // Not opened: nothing to close.
            assertFalse(closeLeftStartSearch(choosing = false, null, start))
        }

    @Test
    fun addingAndReplacingStopsViaSearchUpdatesStopsAndHints() =
        runTest {
            val routing = FakeRouting()
            val directions = DirectionsController(routing, this)
            directions.start("osm:node/1", kunsthaus, GeoPoint(47.3779, 8.5403))
            advanceUntilIdle()
            val open = directions.directions.value!!
            assertEquals("Add stop", endSearchHint(RouteEndChoice.AddStop, open))
            assertEquals("Choose stop", endSearchHint(RouteEndChoice.ReplaceStop(0), open))

            val search = search()
            search.startEditing()
            search.selectRecent(RecentSearch("hb", station), area)
            assertTrue(takeStartPick(search, directions, RouteEndChoice.AddStop))
            assertEquals(
                1,
                directions.directions.value
                    ?.stops
                    ?.size,
            )
            assertEquals(
                "Zürich HB",
                directions.directions.value
                    ?.stops
                    ?.single()
                    ?.name,
            )

            val other =
                PlaceRef("osm:node/31", "Limmatquai", GeoPoint(47.372, 8.543), osm = null, source = PlaceSource.Photon)
            search.startEditing()
            search.selectRecent(RecentSearch("lq", other), area)
            assertTrue(takeStartPick(search, directions, RouteEndChoice.ReplaceStop(0)))
            assertEquals(
                "Limmatquai",
                directions.directions.value
                    ?.stops
                    ?.single()
                    ?.name,
            )

            for (choice in listOf(
                null,
                RouteEndChoice.Other,
                RouteEndChoice.Place,
                RouteEndChoice.AddStop,
                RouteEndChoice.ReplaceStop(0),
                RouteEndChoice.ReplaceStop(3),
            )) {
                val saved = with(RouteEndChoiceSaver) { SaverScope { true }.save(choice) }
                assertEquals(choice, RouteEndChoiceSaver.restore(saved!!))
            }
            assertNull(RouteEndChoiceSaver.restore("stop:-1"))
            assertNull(RouteEndChoiceSaver.restore("stop:abc"))
            assertNull(RouteEndChoiceSaver.restore("unknown"))
        }
}
