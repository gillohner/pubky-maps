package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.ui.SheetStop
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** Where the phone results sheet rests: low over a list that holds only a line, half over results. */
class ResultsSheetRestTest {
    private fun answered(query: String) =
        SearchState(
            mode = SearchMode.Results,
            query = query,
            resultsQuery = query,
            photon = SourceState.Answered,
            pinakes = SourceState.Answered,
        )

    private val kunsthaus =
        SearchResult(
            PlaceRef(
                uri = "https://www.openstreetmap.org/node/1",
                name = "Kunsthaus",
                point = GeoPoint(47.3702, 8.5479),
                osm = null,
                source = PlaceSource.Photon,
                category = "Museum",
                address = "Heimplatz 1, 8001 Zürich",
            ),
            photonRank = 0,
        )

    @Test
    fun aKindOfPlaceWithNothingListedRestsLowOverTheMapsMarksOnceTheyAreRead() {
        // Until the map has read its marks, they may still come as rows: the sheet stays where it is.
        assertNull(resultsSheetRest(answered("cafe"), recents = emptyList()))
        assertEquals(SheetStop.Lowest, resultsSheetRest(answered("cafe").copy(marksRead = true), recents = emptyList()))
        // Everywhere ignores tile marks, and panning stops mark reading, so neither holds the sheet at null.
        assertEquals(SheetStop.Lowest, resultsSheetRest(answered("cafe").copy(scope = SearchScope.Everywhere), recents = emptyList()))
        assertEquals(SheetStop.Lowest, resultsSheetRest(answered("cafe").copy(mapMovedSinceAsked = true), recents = emptyList()))
    }

    @Test
    fun aKindOfPlaceListedOnlyByTileMarksRestsAtHalfAndLoadingOverpassHoldsNull() {
        val mark =
            kunsthaus.copy(
                place = kunsthaus.place.copy(uri = "https://www.openstreetmap.org/node/9", name = "Tile Café"),
                inView = true,
            )
        assertEquals(
            SheetStop.Half,
            resultsSheetRest(answered("cafe").copy(marked = listOf(mark), marksRead = true), recents = emptyList()),
        )
        assertNull(resultsSheetRest(answered("cafe").copy(overpass = SourceState.Loading, marksRead = true), recents = emptyList()))
        assertNull(resultsSheetRest(answered("cafe").copy(offlineMaps = SourceState.Loading, marksRead = true), recents = emptyList()))
    }

    @Test
    fun noResultsRestLow() {
        assertEquals(SheetStop.Lowest, resultsSheetRest(answered("cafe odeon"), recents = emptyList()))
        val inArea = answered("cafe odeon").copy(scope = SearchScope.ThisArea, resultsViewKnown = true)
        assertEquals(SheetStop.Lowest, resultsSheetRest(inArea, recents = emptyList()))
    }

    @Test
    fun searchOfflineWithNothingFoundRestsLow() {
        val offline = answered("kunsthaus").copy(photon = SourceState.Unreachable, pinakes = SourceState.Unreachable)
        assertEquals(SheetStop.Lowest, resultsSheetRest(offline, recents = emptyList()))
    }

    @Test
    fun resultsRestAtHalfAlsoUnderALine() {
        assertEquals(SheetStop.Half, resultsSheetRest(answered("kunsthaus").copy(results = listOf(kunsthaus)), recents = emptyList()))
        val oneMissing = answered("kunsthaus").copy(results = listOf(kunsthaus), pinakes = SourceState.Unreachable)
        assertEquals(SheetStop.Half, resultsSheetRest(oneMissing, recents = emptyList()))
    }

    @Test
    fun aSearchStillRunningWithNothingListedLeavesTheSheetWhereItIs() {
        val running = answered("kunsthaus").copy(photon = SourceState.Loading, pinakes = SourceState.Loading)
        assertNull(resultsSheetRest(running, recents = emptyList()))
        // A line on a missing source while the other still searches: the answer is not in yet.
        assertNull(resultsSheetRest(running.copy(photon = SourceState.Unreachable), recents = emptyList()))
    }

    @Test
    fun recentSearchesRestAtHalf() {
        val blank = SearchState(mode = SearchMode.Results)
        assertEquals(SheetStop.Half, resultsSheetRest(blank, recents = listOf(RecentSearch("kunsthaus"))))
    }
}
