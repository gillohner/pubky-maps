package to.pubky.maps.routing

import to.pubky.maps.links.GeoPoint
import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.Gpx
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

class RouteGpxTest {
    private val kunsthaus = GeoPoint(47.3702, 8.5486)
    private val user = GeoPoint(47.376887, 8.541694)
    private val adler = RouteStart("osm:node/2", GeoPoint(47.3733, 8.5434), "Hotel Adler")
    private val route =
        Route(
            points = listOf(user, GeoPoint(47.3735, 8.545), kunsthaus),
            seconds = 300.0,
            meters = 1_400.0,
        )

    private fun directions(
        mode: TravelMode = TravelMode.Car,
        reversed: Boolean = false,
        from: RouteStart? = null,
        status: RouteStatus = RouteStatus.Found(route, "https://valhalla1.openstreetmap.de"),
    ) = Directions("osm:node/1", kunsthaus, mode, position = user, status = status, reversed = reversed, from = from)

    @Test
    fun theNameSaysWhichWayTheRouteGoesAndHow() {
        assertEquals("To Kunsthaus by car", routeGpxName("Kunsthaus", directions()))
        assertEquals("From Kunsthaus on foot", routeGpxName("Kunsthaus", directions(TravelMode.Walk, reversed = true)))
        assertEquals("Hotel Adler to Kunsthaus by bike", routeGpxName("Kunsthaus", directions(TravelMode.Bike, from = adler)))
        assertEquals(
            "Kunsthaus to Hotel Adler by bike",
            routeGpxName("Kunsthaus", directions(TravelMode.Bike, reversed = true, from = adler)),
        )
    }

    @Test
    fun aFoundRouteIsAGpxFileOfItsLineNamedAfterIt() {
        val file = assertNotNull(routeGpxFile("Kunsthaus", directions()))
        assertEquals("To Kunsthaus by car.gpx", file.name)
        assertEquals(GPX_MIME_TYPE, file.mimeType)
        val track = assertNotNull(Gpx.read(file.text))
        assertEquals("To Kunsthaus by car", track.name)
        assertEquals(route.points, track.lines.single())
    }

    @Test
    fun noFileWithoutARoute() {
        assertNull(routeGpxFile("Kunsthaus", directions(status = RouteStatus.Finding)))
        assertNull(routeGpxFile("Kunsthaus", directions(status = RouteStatus.Unreachable)))
        val onePoint = route.copy(points = listOf(user))
        assertNull(routeGpxFile("Kunsthaus", directions(status = RouteStatus.Found(onePoint, "https://valhalla1.openstreetmap.de"))))
    }
}
