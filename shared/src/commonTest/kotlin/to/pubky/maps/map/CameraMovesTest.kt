package to.pubky.maps.map

import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.camera.CameraAnimation
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.ui.Motion
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** When My location's move starts following, and which animation each camera move takes. */
@OptIn(ExperimentalCoroutinesApi::class)
class CameraMovesTest {
    /** A map whose moves wait for [arrive] (when set) and that records each move's animation. */
    private class FakeMap : CameraMap {
        val animations = mutableListOf<CameraAnimation>()
        var arrive: CompletableDeferred<Unit>? = null
        override var movedByGesture = false

        override fun screenPoint(position: Position): DpOffset = DpOffset(100.dp, 100.dp)

        override val viewSize: DpSize = DpSize(412.dp, 800.dp)
        override val zoom: Double = 14.0

        override suspend fun animate(
            update: CameraUpdate,
            animation: CameraAnimation,
        ) {
            animations += animation
            arrive?.await()
        }

        override suspend fun animateToBounds(
            bounds: BoundingBox,
            fit: CameraFit,
            animation: CameraAnimation,
        ) {
            animations += animation
        }
    }

    private val here = Position(longitude = 8.54, latitude = 47.37)

    @Test
    fun myLocationFollowsOnceItsMoveArrives() =
        runTest {
            val map = FakeMap()
            val moves = CameraMoves(map)
            moves.toUser(here, 15.0)
            assertTrue(moves.following)
            moves.follow(here)
            assertEquals(listOf(Motion.cameraToPlace, Motion.cameraToPlace), map.animations, "in view it eases, and so does each fix")
        }

    @Test
    fun aGestureDuringMyLocationsMoveLeavesTheMapWhereTheUserPutIt() =
        runTest {
            val map = FakeMap().apply { arrive = CompletableDeferred() }
            val moves = CameraMoves(map)
            val job = launch { moves.toUser(here, 15.0) }
            runCurrent()
            // The user's pan cuts the move short; maplibre-compose then resumes the move as if it had arrived.
            map.movedByGesture = true
            moves.onGesture()
            map.movedByGesture = false
            map.arrive?.complete(Unit)
            job.join()
            assertFalse(moves.following)
        }

    @Test
    fun aGestureTheAppHasNotHeardOfYetAlsoKeepsItFromFollowing() =
        runTest {
            val map = FakeMap().apply { arrive = CompletableDeferred() }
            val moves = CameraMoves(map)
            val job = launch { moves.toUser(here, 15.0) }
            runCurrent()
            map.movedByGesture = true
            map.arrive?.complete(Unit)
            job.join()
            assertFalse(moves.following)
        }

    /** My location's move waits; [other] takes the camera meanwhile; the first move then arrives. */
    private fun anotherMoveDuringMyLocationsMove(other: suspend CameraMoves.() -> Unit) =
        runTest {
            val map = FakeMap().apply { arrive = CompletableDeferred() }
            val moves = CameraMoves(map)
            val first = launch { moves.toUser(here, 15.0) }
            runCurrent()
            val second = launch { moves.other() }
            runCurrent()
            map.arrive?.complete(Unit)
            first.join()
            second.join()
            assertFalse(moves.following, "the newer move keeps the map where it went")
            val before = map.animations.size
            moves.follow(here)
            assertEquals(before, map.animations.size, "no fix pulls the map back")
        }

    @Test
    fun aSearchResultOrAPlaceDuringMyLocationsMoveKeepsItFromFollowing() = anotherMoveDuringMyLocationsMove { toPlace(here, 16.0) }

    @Test
    fun aFitDuringMyLocationsMoveKeepsItFromFollowing() =
        anotherMoveDuringMyLocationsMove { toFit(BoundingBox(west = 8.5, south = 47.3, east = 8.6, north = 47.4), CameraFit()) }

    @Test
    fun aClusterOpenedDuringMyLocationsMoveKeepsItFromFollowing() = anotherMoveDuringMyLocationsMove { step(CameraUpdate(zoom = 16.0)) }

    @Test
    fun guidanceStartedDuringMyLocationsMoveKeepsItFromFollowing() = anotherMoveDuringMyLocationsMove { stopFollowing() }

    @Test
    fun theZoomButtonsDuringMyLocationsMoveLetItFollow() =
        runTest {
            val map = FakeMap().apply { arrive = CompletableDeferred() }
            val moves = CameraMoves(map)
            val first = launch { moves.toUser(here, 15.0) }
            runCurrent()
            val second = launch { moves.zoomBy(1.0) }
            runCurrent()
            map.arrive?.complete(Unit)
            first.join()
            second.join()
            assertTrue(moves.following, "a zoom around the middle stays on the user")
        }

    @Test
    fun aGestureOrAnotherMoveEndsFollowingButTheZoomButtonsAndNorthUpDoNot() =
        runTest {
            val map = FakeMap()
            val moves = CameraMoves(map)
            moves.toUser(here, 15.0)
            moves.zoomBy(1.0)
            moves.northUp()
            assertTrue(moves.following)
            moves.onGesture()
            assertFalse(moves.following)
            moves.toUser(here, 15.0)
            moves.toFit(BoundingBox(west = 8.5, south = 47.3, east = 8.6, north = 47.4), CameraFit())
            assertFalse(moves.following, "a fit (results, a route) takes the map elsewhere")
            moves.follow(here)
            assertEquals(5, map.animations.size, "no follow move once it stopped following")
        }

    @Test
    fun everyMoveHasItsAnimation() =
        runTest {
            val map = FakeMap()
            val moves = CameraMoves(map)
            moves.toPlace(here, 16.0)
            moves.toFit(BoundingBox(west = 8.5, south = 47.3, east = 8.6, north = 47.4), CameraFit())
            moves.step(CameraUpdate(zoom = 16.0))
            assertEquals(listOf(Motion.cameraToPlace, Motion.cameraToFit, Motion.cameraToPlace), map.animations)
        }
}
