package to.pubky.maps.map

import androidx.compose.runtime.snapshots.Snapshot
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

/** When a touch ends the map's following while a route guides, and when the map goes back to the user by itself. */
@OptIn(ExperimentalCoroutinesApi::class)
class GuidanceFollowTest {
    private val onUser = CameraPosition(center = Position(longitude = 8.3, latitude = 47.04), zoom = 17.0, bearing = 40.0)
    private val follow = GuidanceFollow().apply { onCamera(GuidedCamera(onUser, byGesture = false, moving = false)) }

    /** One dp at zoom 17 and 47° north is 0.407 m, about 0.00000366° of latitude. */
    private fun movedBy(dp: Int) =
        onUser.copy(center = Position(longitude = onUser.center.longitude, latitude = onUser.center.latitude + dp * 0.00000366))

    private fun gesture(
        to: CameraPosition,
        moving: Boolean = false,
    ) = follow.onCamera(GuidedCamera(to, byGesture = true, moving = moving))

    @Test
    fun aLightTouchPausesTheMapAndDoesNotEndFollowing() {
        gesture(movedBy(12), moving = true)
        assertTrue(follow.held, "no position moves the map out of the finger")
        assertTrue(follow.following)
        gesture(movedBy(30))
        assertFalse(follow.held)
        assertTrue(follow.following)
    }

    @Test
    fun aLightTouchThatRestsOnTheMapStopsPausingIt() {
        gesture(movedBy(12), moving = true)
        follow.letGo()
        assertFalse(follow.held)
        assertTrue(follow.following)
    }

    @Test
    fun aPanAPinchAndATurnEndFollowing() {
        for (to in listOf(movedBy(90), onUser.copy(zoom = 16.0), onUser.copy(bearing = 80.0))) {
            follow.recentre()
            follow.onCamera(GuidedCamera(onUser, byGesture = false, moving = false))
            gesture(to)
            assertFalse(follow.following, "$to")
        }
    }

    @Test
    fun aTurnThroughNorthIsMeasuredTheShortWay() {
        follow.onCamera(GuidedCamera(onUser.copy(bearing = 358.0), byGesture = false, moving = false))
        gesture(onUser.copy(bearing = 3.0))
        assertTrue(follow.following)
    }

    @Test
    fun theMomentumOfAPanFromBeforeStartOrReCentreDoesNotEndFollowing() {
        gesture(movedBy(400))
        assertFalse(follow.following)
        follow.recentre()
        gesture(movedBy(700), moving = true)
        assertTrue(follow.following)
        assertFalse(follow.held)
    }

    private val start = GeoPoint(47.04, 8.3)

    /** The user [meters] further north. */
    private fun on(meters: Int) = start.copy(lat = start.lat + meters / 111_320.0)

    private fun TestScope.after(time: Duration) {
        Snapshot.sendApplyNotifications()
        runCurrent()
        advanceTimeBy(time)
        runCurrent()
    }

    @Test
    fun tenSecondsAfterThePanTheMapGoesBackToAUserWhoMovedOn() =
        runTest {
            val positions = MutableStateFlow(start)
            gesture(movedBy(300))
            backgroundScope.launch { follow.returnToUser(positions) }
            after(5.seconds)
            positions.value = on(80)
            after(4.seconds)
            assertFalse(follow.following, "9 s after the touch")
            after(2.seconds)
            assertTrue(follow.following)
        }

    @Test
    fun eachTouchStartsTheTenSecondsAgain() =
        runTest {
            val positions = MutableStateFlow(start)
            gesture(movedBy(300))
            backgroundScope.launch { follow.returnToUser(positions) }
            after(8.seconds)
            gesture(movedBy(500))
            positions.value = on(120)
            after(8.seconds)
            assertFalse(follow.following)
            positions.value = on(240)
            after(3.seconds)
            assertTrue(follow.following)
        }

    @Test
    fun theMapStaysWhereAUserWhoStandsStillPutIt() =
        runTest {
            val positions = MutableStateFlow(start)
            gesture(movedBy(300))
            backgroundScope.launch { follow.returnToUser(positions) }
            after(5.seconds)
            positions.value = on(12)
            after(60.seconds)
            assertFalse(follow.following, "at a red light")
            positions.value = on(30)
            after(1.seconds)
            assertTrue(follow.following, "and goes back once they drive on")
        }

    @Test
    fun itDoesNotGoBackUnderAFingerThatRestsAfterAPan() =
        runTest {
            val positions = MutableStateFlow(start)
            gesture(movedBy(300), moving = true)
            follow.letGo()
            backgroundScope.launch { follow.returnToUser(positions) }
            after(5.seconds)
            positions.value = on(200)
            after(30.seconds)
            assertFalse(follow.following)
            gesture(movedBy(300))
            after(11.seconds)
            positions.value = on(300)
            after(1.seconds)
            assertTrue(follow.following, "but once it lifted")
        }

    @Test
    fun guidedPlaceDetailTextKeepsFactsDotAndDistanceUnit() {
        val place =
            PlaceRef(
                uri = "https://osm.org/node/1",
                name = "Conditorei Schober",
                point = GeoPoint(47.37162, 8.54531),
                osm = null,
                source = PlaceSource.Map,
                address = "Napfgasse 4, 8001 Zürich",
                category = "Café",
            )
        val detail = guidedPlaceDetailText(place, GeoPoint(47.37000, 8.54531), DistanceUnit.Kilometres)
        assertEquals("Café\u00A0· Napfgasse 4, 8001 Zürich\u00A0· 180\u00A0m", detail)
    }
}
