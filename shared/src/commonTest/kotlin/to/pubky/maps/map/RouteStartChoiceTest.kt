package to.pubky.maps.map

import kotlinx.coroutines.test.runTest
import org.maplibre.compose.location.LocationPermission
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.NoLocationReason
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.Routing
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.SearchResult
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RouteStartChoiceTest {
    private val noRouting =
        object : Routing {
            override suspend fun route(
                points: List<GeoPoint>,
                mode: TravelMode,
            ): RouteAnswer = RouteAnswer.Unreachable
        }

    private val hotel =
        PlacePageState(
            PlaceRef("osm:node/9", "Hotel Adler", GeoPoint(47.3667, 8.545), osm = null, source = PlaceSource.Photon),
        )

    @Test
    fun startHereChoosesThePlaceUnderItsNameAndClearsItAgain() =
        runTest {
            val directions = DirectionsController(noRouting, this)
            val choice = assertNotNull(routeStartChoice(directions, directions.chosenStart.value, hotel))
            assertFalse(choice.chosen)
            choice.onToggle()
            assertEquals(RouteStart("osm:node/9", GeoPoint(47.3667, 8.545), "Hotel Adler"), directions.chosenStart.value)
            val chosen = assertNotNull(routeStartChoice(directions, directions.chosenStart.value, hotel))
            assertTrue(chosen.chosen)
            chosen.onToggle()
            assertNull(directions.chosenStart.value)
        }

    @Test
    fun anotherPlaceAsTheStartLeavesThisOneUnchosenAndATapMovesTheStartHere() =
        runTest {
            val directions = DirectionsController(noRouting, this)
            directions.chooseStart(RouteStart("osm:node/1", GeoPoint(47.0, 8.0), "Kunsthaus"))
            val choice = assertNotNull(routeStartChoice(directions, directions.chosenStart.value, hotel))
            assertFalse(choice.chosen)
            choice.onToggle()
            assertEquals("osm:node/9", directions.chosenStart.value?.placeUri)
        }

    @Test
    fun noStartHereWithoutRoutingOrAPoint() =
        runTest {
            assertNull(routeStartChoice(null, null, hotel))
            val noPoint = PlacePageState(PlaceRef("osm:node/9", "Hotel Adler", null, osm = null, source = PlaceSource.Photon))
            assertNull(routeStartChoice(DirectionsController(noRouting, this), null, noPoint))
        }

    @Test
    fun theShopBesideTheStartIsNotStartingHereAndATapMovesTheStartToIt() =
        runTest {
            val directions = DirectionsController(noRouting, this)
            val bakery = page("osm:node/21", "Bakery", GeoPoint(47.37000, 8.54000), OsmId(OsmType.Node, 21))
            val florist = page("osm:node/22", "Florist", GeoPoint(47.37002, 8.54002), OsmId(OsmType.Node, 22))
            assertNotNull(routeStartChoice(directions, null, bakery)).onToggle()
            assertEquals(OsmId(OsmType.Node, 21), directions.chosenStart.value?.osm)
            assertTrue(assertNotNull(routeStartChoice(directions, directions.chosenStart.value, bakery)).chosen)
            val next = assertNotNull(routeStartChoice(directions, directions.chosenStart.value, florist))
            assertFalse(next.chosen)
            next.onToggle()
            assertEquals("Florist", directions.chosenStart.value?.name)
        }

    private fun page(
        uri: String,
        name: String,
        point: GeoPoint,
        osm: OsmId,
    ) = PlacePageState(PlaceRef(uri, name, point, osm = osm, source = PlaceSource.Map))

    @Test
    fun theStartReachedThroughAnotherLinkIsChosenOnItsPage() =
        runTest {
            val directions = DirectionsController(noRouting, this)
            directions.chooseStart(RouteStart("https://www.openstreetmap.org/node/9", GeoPoint(47.36671, 8.54502), "Hotel Adler"))
            assertTrue(assertNotNull(routeStartChoice(directions, directions.chosenStart.value, hotel)).chosen)
        }

    @Test
    fun aChosenStartAsksNothingAboutTheUsersPosition() {
        val off = LocationPermission.NotGranted(canRequest = true)
        assertNull(directionsLocationStep(fromChosenStart = true, off, trackingUnavailable = false, hasFix = false))
        assertNull(directionsLocationStep(fromChosenStart = true, off, trackingUnavailable = true, hasFix = false))
        assertEquals(
            MyLocationStep.RequestPermission,
            directionsLocationStep(fromChosenStart = false, off, trackingUnavailable = false, hasFix = false),
        )
    }

    @Test
    fun aRouteRestoredAtStartNeverBringsUpThePermissionDialog() {
        fun restored(
            permission: LocationPermission,
            hasFix: Boolean = false,
        ) = directionsLocationStep(fromChosenStart = false, permission, trackingUnavailable = false, hasFix = hasFix, mayAsk = false)
        for (permission in listOf(LocationPermission.NotDetermined, LocationPermission.NotGranted(canRequest = true))) {
            assertEquals(MyLocationStep.ExplainPermissionOff, restored(permission))
            // The route then says why, with a button that asks ("Allow location").
            assertEquals(NoLocationReason.AccessNotAllowed, missingPositionReason(permission, trackingUnavailable = false))
        }
        val refusedForGood = LocationPermission.NotGranted(canRequest = false)
        assertEquals(MyLocationStep.ExplainPermissionOff, restored(refusedForGood))
        assertEquals(NoLocationReason.AccessOff, missingPositionReason(refusedForGood, trackingUnavailable = false))
    }

    @Test
    fun aSearchResultIsTheStartAtItsPointUnderItsNameAndElement() {
        val station = OsmId(OsmType.Node, 3_000_000)
        val result =
            SearchResult(PlaceRef("osm:node/3000000", "Zürich HB", GeoPoint(47.378, 8.540), osm = station, source = PlaceSource.Photon))
        assertEquals(RouteStart("osm:node/3000000", GeoPoint(47.378, 8.540), "Zürich HB", station), routeStartOf(result))
        // A web page no source placed: no route starts there.
        assertNull(
            routeStartOf(SearchResult(PlaceRef("https://example.invalid/", "A page", null, osm = null, source = PlaceSource.Pinakes))),
        )
    }

    @Test
    fun startHereUsesMapViewOrSearchPointFirstThenCardPoint() =
        runTest {
            val directions = DirectionsController(noRouting, this)
            val viewPlace =
                PlaceRef(
                    uri = "https://maps.google.com/?ll=47.37,8.54",
                    name = "Kunsthaus",
                    point = GeoPoint(47.37, 8.54),
                    osm = null,
                    source = PlaceSource.LinkText,
                    pointIsView = true,
                )
            val viewChoice = assertNotNull(routeStartChoice(directions, null, PlacePageState(viewPlace)))
            viewChoice.onToggle()
            assertEquals(GeoPoint(47.37, 8.54), directions.chosenStart.value?.point)

            directions.clearStart()
            val searchPlace =
                PlaceRef(
                    uri = "geo:47.37,8.54?q=Test",
                    name = null,
                    point = GeoPoint(47.37, 8.54),
                    osm = null,
                    source = PlaceSource.LinkText,
                    query = "Test",
                )
            val searchChoice = assertNotNull(routeStartChoice(directions, null, PlacePageState(searchPlace)))
            searchChoice.onToggle()
            assertEquals(GeoPoint(47.37, 8.54), directions.chosenStart.value?.point)

            directions.clearStart()
            val card =
                PlaceCardInfo(
                    id = "c1",
                    uri = viewPlace.uri,
                    name = "Kunsthaus",
                    type = "Museum",
                    category = "tourism/museum",
                    address = null,
                    lat = 47.3702,
                    lon = 8.5486,
                    description = null,
                    image = null,
                    credits = emptyList(),
                    attribution = null,
                    alsoOn = emptyList(),
                    refs = emptyList(),
                    collections = 0,
                    facts = emptyMap(),
                )
            val choice = assertNotNull(routeStartChoice(directions, null, PlacePageState(viewPlace, card = card)))
            choice.onToggle()
            assertEquals(GeoPoint(47.3702, 8.5486), directions.chosenStart.value?.point)
        }
}
