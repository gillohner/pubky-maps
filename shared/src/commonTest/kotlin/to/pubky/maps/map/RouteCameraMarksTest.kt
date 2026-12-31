package to.pubky.maps.map

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.routing.CameraKind
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteCamera
import to.pubky.maps.routing.RouteCameras
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Which cameras of a route the map marks: exact ones on a planned Car route only. */
class RouteCameraMarksTest {
    private val berlin = GeoPoint(52.5200, 13.4050)
    private val potsdam = GeoPoint(52.3906, 13.0645)
    private val route = Route(listOf(berlin, potsdam), 1_900.0, 35_000.0)
    private val speed = RouteCamera(CameraKind.Speed, GeoPoint(52.47, 13.28), 12_000.0)
    private val redLight = RouteCamera(CameraKind.RedLight, GeoPoint(52.43, 13.17), 26_000.0)

    private fun directions(
        mode: TravelMode = TravelMode.Car,
        status: RouteStatus = RouteStatus.Found(route, "s"),
        guiding: Boolean = false,
        cameras: RouteCameras? = RouteCameras(listOf(speed, redLight), dangerZones = 0),
    ) = Directions("osm:node/1", potsdam, mode, berlin, status, guiding = guiding, cameras = cameras)

    @Test
    fun aPlannedCarRouteMarksEachOfItsCamerasAtItsSpot() {
        val marks = routeCameraMarks(directions())
        assertEquals(listOf(speed, redLight), marks)
        val features = routeCameraFeatures(marks).features
        assertEquals(2, features.size)
        assertEquals(13.28, features[0].geometry.coordinates.longitude)
        assertEquals(52.47, features[0].geometry.coordinates.latitude)
    }

    @Test
    fun guidingOtherModesAndRoutesNotFoundMarkNone() {
        assertTrue(routeCameraMarks(directions(guiding = true)).isEmpty())
        assertTrue(routeCameraMarks(directions(mode = TravelMode.Bike)).isEmpty())
        assertTrue(routeCameraMarks(directions(mode = TravelMode.Walk)).isEmpty())
        assertTrue(routeCameraMarks(directions(status = RouteStatus.Finding)).isEmpty())
        assertTrue(routeCameraMarks(null).isEmpty())
    }

    @Test
    fun notCheckedYetOrOnlyDangerZonesMarkNone() {
        // Until the route is checked there is nothing to mark.
        assertTrue(routeCameraMarks(directions(cameras = null)).isEmpty())
        // France's danger zones have no spot to mark.
        assertTrue(routeCameraMarks(directions(cameras = RouteCameras(emptyList(), dangerZones = 2))).isEmpty())
    }
}
