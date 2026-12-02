package to.pubky.maps.android

import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import kotlinx.datetime.LocalDate
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceHeader
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.tracks.GPX_MIME_TYPE
import to.pubky.maps.tracks.Gpx
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.ui.PubkyMapsTheme

/**
 * A found route's card has a button that shares the route as a GPX file named after the place and
 * the way the route goes; none while no route is found, and none where the app cannot share a file.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w412dp-h915dp")
class RouteCardShareGpxTest {
    @get:Rule
    val compose = createComposeRule()

    private val kunsthaus = GeoPoint(47.3702, 8.5486)
    private val user = GeoPoint(47.376887, 8.541694)
    private val route = Route(listOf(user, GeoPoint(47.3735, 8.545), kunsthaus), seconds = 300.0, meters = 1_400.0)
    private val found = RouteStatus.Found(route, "https://valhalla1.openstreetmap.de")

    private val shared = ArrayList<SharedFile>()

    private fun card(
        status: RouteStatus = found,
        canShare: Boolean = true,
        from: RouteStart? = null,
    ) {
        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                PlaceHeader(
                    PlacePageState(PlaceRef("osm:node/1", "Kunsthaus", kunsthaus, null, PlaceSource.Pinakes), loading = emptySet()),
                    PlacePageContext(
                        now = LocalDateTime(LocalDate.parse("2026-11-25"), LocalTime(12, 0)),
                        nowMillis = 1_795_608_000_000,
                        timeZone = TimeZone.UTC,
                        language = "en",
                        distance = null,
                    ),
                    PlacePageActions(
                        onClose = {},
                        onShare = {},
                        openIn = emptyList(),
                        onOpenIn = {},
                        onOpenLink = {},
                        onLoadMorePosts = {},
                        directions =
                            DirectionsUi(
                                Directions("osm:node/1", kunsthaus, TravelMode.Bike, position = user, status = status, from = from),
                                onMode = {},
                                onSteps = {},
                                onStep = {},
                                onClose = {},
                                onSwap = {},
                                onRetry = {},
                                onOpenSettings = null,
                                credits = emptyList(),
                                onFromYourLocation = {},
                                onShareGpx = if (canShare) ({ shared += it }) else null,
                            ),
                    ),
                )
            }
        }
    }

    @Test
    fun theButtonSharesTheRouteAsAGpxFileNamedAfterThePlace() {
        card()
        compose.onNodeWithContentDescription("Share route as GPX file").performClick()
        compose.waitUntil(5_000) { shared.isNotEmpty() }
        val file = shared.single()
        assertEquals("To Kunsthaus by bike.gpx", file.name)
        assertEquals(GPX_MIME_TYPE, file.mimeType)
        assertEquals(route.points, checkNotNull(Gpx.read(file.text)).lines.single())
    }

    @Test
    fun aRouteFromAChosenStartIsNamedFromIt() {
        card(from = RouteStart("osm:node/2", GeoPoint(47.3733, 8.5434), "Hotel Adler"))
        compose.onNodeWithContentDescription("Share route as GPX file").performClick()
        compose.waitUntil(5_000) { shared.isNotEmpty() }
        assertEquals("Hotel Adler to Kunsthaus by bike.gpx", shared.single().name)
    }

    @Test
    fun noButtonWhileTheRouteIsBeingFound() {
        card(status = RouteStatus.Finding)
        compose.onNodeWithContentDescription("Share route as GPX file").assertDoesNotExist()
    }

    @Test
    fun noButtonWhenNoRouteCame() {
        card(status = RouteStatus.Unreachable)
        compose.onNodeWithContentDescription("Share route as GPX file").assertDoesNotExist()
    }

    @Test
    fun noButtonForARouteWithoutALineToWrite() {
        card(status = RouteStatus.Found(route.copy(points = listOf(user)), "https://valhalla1.openstreetmap.de"))
        compose.onNodeWithContentDescription("Share route as GPX file").assertDoesNotExist()
    }

    @Test
    fun noButtonWhereTheAppCannotShareAFile() {
        card(canShare = false)
        compose.onNodeWithContentDescription("Share route as GPX file").assertDoesNotExist()
    }
}
