package to.pubky.maps.map

import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import to.pubky.maps.place.PlaceRef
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
    fun uncoveredMapTargetKeyPrefersPlaceThenCollectionThenOpenSearchResults() {
        assertEquals("place-a", uncoveredMapTargetKey("place-a", "col-1", searchOpen = true))
        assertEquals("col-1", uncoveredMapTargetKey(null, "col-1", searchOpen = true))
        assertEquals(RESULTS_UNCOVERED_KEY, uncoveredMapTargetKey(null, null, searchOpen = true))
        assertNull(uncoveredMapTargetKey(null, null, searchOpen = false))
    }
}
