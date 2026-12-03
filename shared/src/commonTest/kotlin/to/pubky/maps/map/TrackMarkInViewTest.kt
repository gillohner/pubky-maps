package to.pubky.maps.map

import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

@OptIn(ExperimentalCoroutinesApi::class)
class TrackMarkInViewTest {
    private val phone = DpSize(412.dp, 915.dp)

    @Test
    fun aMarkInTheMapLeftInViewMovesNothing() {
        // Under the bar (112 dp) and above the card (300 dp) with its margin (24 dp): 112..591 dp high, 32..380 dp across.
        assertNull(trackMarkCentre(DpOffset(206.dp, 400.dp), phone, cardCover = 300.dp))
        assertNull(trackMarkCentre(DpOffset(32.dp, 591.dp), phone, cardCover = 300.dp))
    }

    @Test
    fun aMarkUnderTheCardMovesToTheMiddleOfTheMapLeftInView() {
        // The room's middle is (206, 351.5): the camera's centre (206, 457.5) moves by the mark's distance to it.
        assertEquals(DpOffset(206.dp, 806.dp), trackMarkCentre(DpOffset(206.dp, 700.dp), phone, cardCover = 300.dp))
    }

    @Test
    fun aMarkUnderTheBarOrOffTheScreenMovesToo() {
        assertEquals(DpOffset(206.dp, 206.dp), trackMarkCentre(DpOffset(206.dp, 100.dp), phone, cardCover = 300.dp))
        assertEquals(DpOffset(794.dp, 457.5.dp), trackMarkCentre(DpOffset(794.dp, 351.5.dp), phone, cardCover = 300.dp))
        assertEquals(DpOffset(-394.dp, 457.5.dp), trackMarkCentre(DpOffset(-394.dp, 351.5.dp), phone, cardCover = 300.dp))
    }

    @Test
    fun aTallerCardLeavesLessRoom() {
        val point = DpOffset(206.dp, 550.dp)
        assertNull(trackMarkCentre(point, phone, cardCover = 300.dp))
        // A card at a large font covers 400 dp: the room ends at 491 dp.
        assertTrue(trackMarkCentre(point, phone, cardCover = 400.dp) != null)
    }

    @Test
    fun aMarkThatCannotBeProjectedMovesNothing() {
        assertNull(trackMarkCentre(null, phone, cardCover = 300.dp))
    }

    @Test
    fun aMovedMarkOutOfViewPansTheMap() =
        runTest {
            val map = FlatMap()
            val marks = MutableStateFlow<GeoPoint?>(null)
            val job = launch { keepTrackMarkInView(marks, map) { 300.dp } }
            runCurrent()
            // In view: nothing moves.
            marks.value = map.pointAt(DpOffset(206.dp, 300.dp))
            runCurrent()
            assertEquals(emptyList(), map.centred)
            // Under the card: the mark comes to the middle of the room, the zoom kept.
            val under = map.pointAt(DpOffset(206.dp, 700.dp))
            marks.value = under
            runCurrent()
            assertEquals(listOf(DpOffset(206.dp, 806.dp)), map.centred)
            assertEquals(DpOffset(206.dp, 351.5.dp), map.screenPoint(under))
            // Cleared (the card closed): nothing moves.
            marks.value = null
            runCurrent()
            assertEquals(1, map.centred.size)
            job.cancel()
        }

    @Test
    fun aMarkKeptOverARotationMovesNothing() =
        runTest {
            val map = FlatMap()
            // The user panned away from the mark before the phone turned.
            val kept = map.pointAt(DpOffset(206.dp, 1500.dp))
            keepTrackMarkInView(flowOf(kept), map) { 300.dp }
            assertEquals(emptyList(), map.centred)
        }

    @Test
    fun aDragDuringAPanIsJudgedByItsLastMarkOnly() =
        runTest {
            val map = FlatMap()
            map.hold = CompletableDeferred()
            val marks = MutableStateFlow<GeoPoint?>(null)
            val job = launch { keepTrackMarkInView(marks, map) { 300.dp } }
            runCurrent()
            val first = map.pointAt(DpOffset(206.dp, 700.dp))
            marks.value = first
            runCurrent()
            assertEquals(1, map.centred.size)
            // While the map pans, the drag goes on: two moves the pan leaves off the screen, then one it brings into view.
            marks.value = map.pointAt(DpOffset(206.dp, 1300.dp))
            runCurrent()
            marks.value = map.pointAt(DpOffset(206.dp, 1400.dp))
            runCurrent()
            val last = map.pointAt(DpOffset(206.dp, 600.dp))
            marks.value = last
            runCurrent()
            map.hold?.complete(Unit)
            runCurrent()
            // The pan moved everything up 348.5 dp: the last mark is at 251.5 dp, in view, so nothing more moves.
            assertEquals(1, map.centred.size)
            assertEquals(DpOffset(206.dp, 251.5.dp), map.screenPoint(last))
            job.cancel()
        }

    @Test
    fun aMarkClearedDuringAPanMovesNothingMore() =
        runTest {
            val map = FlatMap()
            map.hold = CompletableDeferred()
            val marks = MutableStateFlow<GeoPoint?>(null)
            val job = launch { keepTrackMarkInView(marks, map) { 300.dp } }
            runCurrent()
            marks.value = map.pointAt(DpOffset(206.dp, 700.dp))
            runCurrent()
            // A move the pan leaves off the screen, then the card closes (a search over the track).
            marks.value = map.pointAt(DpOffset(206.dp, 1400.dp))
            runCurrent()
            marks.value = null
            runCurrent()
            map.hold?.complete(Unit)
            runCurrent()
            assertEquals(1, map.centred.size)
            job.cancel()
        }

    @Test
    fun aPanTheUserTakesOverLeavesTheNextMoveFollowed() =
        runTest {
            val map = FlatMap()
            map.takenOver = 1
            val marks = MutableStateFlow<GeoPoint?>(null)
            val job = launch { keepTrackMarkInView(marks, map) { 300.dp } }
            runCurrent()
            // A finger on the map cancels the pan, as MapLibre cancels an animation a gesture takes.
            marks.value = map.pointAt(DpOffset(206.dp, 700.dp))
            runCurrent()
            assertEquals(1, map.centred.size)
            assertTrue(job.isActive)
            // The next move out of view pans again.
            marks.value = map.pointAt(DpOffset(206.dp, 800.dp))
            runCurrent()
            assertEquals(2, map.centred.size)
            job.cancel()
        }

    @Test
    fun aMarkWaitsForTheCameraToRest() =
        runTest {
            val map = FlatMap()
            map.moving.value = true
            val marks = MutableStateFlow<GeoPoint?>(null)
            val job = launch { keepTrackMarkInView(marks, map) { 300.dp } }
            runCurrent()
            // The track's fit is still running: judged once it has ended, from where it left the map.
            marks.value = map.pointAt(DpOffset(206.dp, 700.dp))
            runCurrent()
            assertEquals(emptyList(), map.centred)
            map.moving.value = false
            runCurrent()
            assertEquals(listOf(DpOffset(206.dp, 806.dp)), map.centred)
            job.cancel()
        }

    /** A flat map of [size]: 1 dp a millionth of a degree each way, so a pan moves every point by as much. */
    private class FlatMap(
        override val size: DpSize = DpSize(412.dp, 915.dp),
    ) : KeepInViewMap {
        override val moving = MutableStateFlow(false)
        var centre = GeoPoint(0.0, 0.0)
        override val camera get() = MapView(lat = centre.lat, lon = centre.lon, zoom = 14.0)
        val centred = mutableListOf<DpOffset>()

        /** Holds each pan until completed, as a running animation does. */
        var hold: CompletableDeferred<Unit>? = null

        /** How many of the next pans a gesture takes over (cancelled before they end). */
        var takenOver = 0

        fun pointAt(screen: DpOffset): GeoPoint =
            GeoPoint(
                lat = centre.lat - (screen.y - size.height / 2).degrees(),
                lon = centre.lon + (screen.x - size.width / 2).degrees(),
            )

        override fun screenPoint(point: GeoPoint): DpOffset =
            DpOffset(
                x = size.width / 2 + ((point.lon - centre.lon) * 1e6).dp(),
                y = size.height / 2 - ((point.lat - centre.lat) * 1e6).dp(),
            )

        override suspend fun centreOn(centre: DpOffset) {
            centred += centre
            // The animation ends with the map moved there.
            val target = pointAt(centre)
            if (takenOver > 0) {
                takenOver--
                throw CancellationException("A newer input owns the camera")
            }
            hold?.await()
            this.centre = target
        }

        private fun Dp.degrees(): Double = value / 1e6

        private fun Double.dp(): Dp = toFloat().dp
    }
}
