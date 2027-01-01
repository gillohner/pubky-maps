package to.pubky.maps.map

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.OVERNIGHT_QUERY
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchState
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapRouteUiStateTest {
    @Test
    fun roomsAndPageRoomsFilterByUriAndReflectSheetAtTop() =
        runTest {
            val ui =
                MapRouteUiState(
                    tappedState = mutableStateOf<PlaceRef?>(null),
                    routeHostPlaceState = mutableStateOf<PlaceRef?>(null),
                    choosingEndState = mutableStateOf<RouteEndChoice?>(null),
                    pickingMapEndState = mutableStateOf<RouteEndChoice?>(null),
                    pickingAreaState = mutableStateOf(false),
                    trackMarkState = mutableStateOf<TrackMarkAt?>(null),
                    savedPinJobState = mutableStateOf(null),
                    onMapRoutePickState = mutableStateOf(null),
                    guidedTappedPlaceState = mutableStateOf<PlaceRef?>(null),
                    mapDataShown = mutableStateOf(false),
                    uncoveredMapState = mutableStateOf<Pair<String, DpRect>?>(null),
                    sheetAtTopState = mutableStateOf(false),
                    cardCoverState = mutableStateOf<Dp?>(null),
                    trackCardPlacedForState = mutableLongStateOf(-1L),
                    sheetMovedState = mutableStateOf(false),
                )

            val rect = DpRect(10.dp, 20.dp, 300.dp, 500.dp)
            ui.uncoveredMapState.value = "place-a" to rect
            ui.sheetAtTopState.value = false
            ui.pickingAreaState.value = true

            assertTrue(ui.pickingArea)
            assertEquals(rect, ui.roomsOf("place-a").first())
            assertNull(ui.roomsOf("place-b").first())
            assertEquals(PageRoom(rect, sheetAtTop = false), ui.pageRoomsOf("place-a").first())
            assertNull(ui.pageRoomsOf("place-b").first())

            ui.sheetAtTopState.value = true
            ui.pickingAreaState.value = false

            assertFalse(ui.pickingArea)
            assertNull(ui.collectionLinkedGenState.value)
            assertEquals(PageRoom(rect, sheetAtTop = true), ui.pageRoomsOf("place-a").first())
        }

    @Test
    fun placingThePinOfAddASpotBlocksMapTapsAsPickingAnAreaDoes() {
        val ui =
            MapRouteUiState(
                tappedState = mutableStateOf<PlaceRef?>(null),
                routeHostPlaceState = mutableStateOf<PlaceRef?>(null),
                choosingEndState = mutableStateOf<RouteEndChoice?>(null),
                pickingMapEndState = mutableStateOf<RouteEndChoice?>(null),
                pickingAreaState = mutableStateOf(false),
                trackMarkState = mutableStateOf<TrackMarkAt?>(null),
                savedPinJobState = mutableStateOf(null),
                onMapRoutePickState = mutableStateOf(null),
                guidedTappedPlaceState = mutableStateOf<PlaceRef?>(null),
                mapDataShown = mutableStateOf(false),
                uncoveredMapState = mutableStateOf<Pair<String, DpRect>?>(null),
                sheetAtTopState = mutableStateOf(false),
                cardCoverState = mutableStateOf<Dp?>(null),
                trackCardPlacedForState = mutableLongStateOf(-1L),
                sheetMovedState = mutableStateOf(false),
            )
        assertFalse(ui.mapTapsBlocked)

        ui.pickingSpotState.value = true
        assertTrue(ui.mapTapsBlocked)
        // Placing the pin is no area pick: the map keeps its layers.
        assertFalse(ui.pickingArea)

        ui.pickingSpotState.value = false
        ui.pickingAreaState.value = true
        assertTrue(ui.mapTapsBlocked)
    }

    @Test
    fun foragingPinsOpenNoPanelWhileThePinOfAddASpotOrAnAreaIsPicked() {
        assertTrue(foragingPinOpens(alongRouteOpen = false, mapTapsBlocked = false))
        // The panel would cover the pin and Pick this spot.
        assertFalse(foragingPinOpens(alongRouteOpen = false, mapTapsBlocked = true))
        assertFalse(foragingPinOpens(alongRouteOpen = true, mapTapsBlocked = false))
    }

    @Test
    fun addASpotIsOfferedOnlyOverTheOvernightViewsResultsWithPlacesAndNoGuidance() {
        val overnight =
            SearchState(mode = SearchMode.Results, query = OVERNIGHT_QUERY, resultsQuery = OVERNIGHT_QUERY, overnightView = true)
        assertTrue(addSpotOffered(overnight, placesAvailable = true, guiding = false))

        // Each of these takes the button and so the pin away, else the map's taps would stay blocked under no pin.
        assertFalse(addSpotOffered(null, placesAvailable = true, guiding = false))
        assertFalse(addSpotOffered(overnight.copy(overnightView = false), placesAvailable = true, guiding = false))
        assertFalse(addSpotOffered(overnight.copy(mode = SearchMode.Editing), placesAvailable = true, guiding = false))
        assertFalse(addSpotOffered(overnight.copy(mode = SearchMode.Idle), placesAvailable = true, guiding = false))
        assertFalse(addSpotOffered(overnight, placesAvailable = false, guiding = false))
        assertFalse(addSpotOffered(overnight, placesAvailable = true, guiding = true))
    }

    @Test
    fun addAMissingPlaceIsForAPlaceToSleepOnlyOnThePageOfAnOvernightViewsPick() {
        val spot = PlaceRef(uri = "geo:13.74,100.5", name = null, point = null, osm = null, source = PlaceSource.Coordinates)
        val picked =
            SearchState(
                mode = SearchMode.Selected,
                query = OVERNIGHT_QUERY,
                resultsQuery = OVERNIGHT_QUERY,
                overnightView = true,
                selected = SearchResult(spot),
            )
        assertTrue(addsOvernightPlace(picked, spot.uri))

        // A page of its own (a long-press, a link) over the pick, another search, or no search: any place type first.
        assertFalse(addsOvernightPlace(picked, "geo:35.68,139.76"))
        assertFalse(addsOvernightPlace(picked, null))
        assertFalse(addsOvernightPlace(picked.copy(overnightView = false), spot.uri))
        assertFalse(addsOvernightPlace(picked.copy(mode = SearchMode.Results), spot.uri))
        assertFalse(addsOvernightPlace(null, spot.uri))
    }

    @Test
    fun uncoveredMapTargetKeyPrefersPlaceThenCollectionThenOpenSearchResults() {
        assertEquals("place-a", uncoveredMapTargetKey("place-a", "col-1", searchOpen = true))
        assertEquals("col-1", uncoveredMapTargetKey(null, "col-1", searchOpen = true))
        assertEquals(RESULTS_UNCOVERED_KEY, uncoveredMapTargetKey(null, null, searchOpen = true))
        assertNull(uncoveredMapTargetKey(null, null, searchOpen = false))
    }
}
