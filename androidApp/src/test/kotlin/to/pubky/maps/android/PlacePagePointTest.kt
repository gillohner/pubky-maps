package to.pubky.maps.android

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import to.pubky.maps.config.AppSettings
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.InstalledApps
import to.pubky.maps.links.LinkFormat
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.MapLinks
import to.pubky.maps.links.OpenIn
import to.pubky.maps.links.OpenInAction
import to.pubky.maps.links.OpenedLink
import to.pubky.maps.links.TravelMode
import to.pubky.maps.map.MapPlacesLayer
import to.pubky.maps.map.ShownPlace
import to.pubky.maps.map.StartDirections
import to.pubky.maps.map.rememberPlacePage
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.OpenInApps
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.RouteAnswer
import to.pubky.maps.routing.Routing
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.PubkyMapsTheme
import to.pubky.maps.ui.SheetStop

/**
 * Coordinates on a composed place page: unpinned search and view links without a Pinakes card still
 * drive Directions, Add stop, Start here, Open in, distance and local time from the link's point
 * while keeping strict pin/save/note points null.
 */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w1280dp-h800dp-notnight-mdpi")
class PlacePagePointTest {
    @get:Rule
    val compose = createComposeRule()

    @Test
    fun searchGeoLinkWithoutCardShowsDirectionsAndOpenInOnComposedPage() {
        val searchLinkPoint = GeoPoint(47.37, 8.54)
        val searchGeoPlace =
            PlaceRef(
                uri = "geo:47.37,8.54?q=Test",
                name = null,
                point = searchLinkPoint,
                osm = null,
                source = PlaceSource.LinkText,
                query = "Test",
            )
        assertFalse(searchGeoPlace.pinned)

        val emptyPlaceData =
            object : PlaceData {
                override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = SourceAnswer.Unreachable

                override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = SourceAnswer.Unreachable

                override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = SourceAnswer.Unreachable

                override suspend fun placesIn(
                    bbox: GeoBox,
                    cursor: String?,
                ): SourceAnswer<MapPlacesPage> = SourceAnswer.Unreachable

                override suspend fun views(
                    uris: List<String>,
                    viewer: String?,
                ): SourceAnswer<List<ResourceView>> = SourceAnswer.Unreachable

                override suspend fun posts(
                    resourceId: String,
                    embeds: Boolean,
                    skip: Int,
                    limit: Int,
                ): SourceAnswer<List<PlacePost>> = SourceAnswer.Unreachable

                override suspend fun people(
                    ids: List<String>,
                    viewer: String?,
                ): SourceAnswer<List<PlacePerson>> = SourceAnswer.Unreachable
            }

        val fakeLinks =
            object : MapLinks {
                override fun read(text: String): OpenedLink? = null

                override suspend fun open(
                    text: String,
                    pinakesServers: List<String>,
                ): OpenedLink? = null

                override fun placeLink(
                    format: LinkFormat,
                    place: LinkTarget,
                ): String = "https://example.invalid/${format.name}/${place.point.lat},${place.point.lon}"

                override fun directionsLink(
                    format: LinkFormat,
                    place: LinkTarget,
                    mode: TravelMode,
                ): String? = null
            }

        val fakeInstalled =
            object : InstalledApps {
                override fun isInstalled(packageName: String): Boolean = false

                override fun canOpenGeo(): Boolean = true
            }

        val directedTo = mutableListOf<Pair<String, GeoPoint>>()
        val openedExternal = mutableListOf<OpenInAction>()
        var directionsController: DirectionsController? = null

        compose.setContent {
            PubkyMapsTheme(darkTheme = false) {
                val scope = rememberCoroutineScope()
                val places =
                    remember(scope) {
                        val dirs =
                            DirectionsController(
                                Routing { _, _ -> RouteAnswer.Unreachable },
                                scope,
                            ).also { directionsController = it }
                        PlaceServices(
                            pages = PlacePageController(emptyPlaceData, cache = null, scope = scope),
                            layer = MapPlacesLayer(emptyPlaceData, scope),
                            data = emptyPlaceData,
                            directions = dirs,
                        )
                    }
                val openIn =
                    remember {
                        OpenInApps(
                            actions = { place ->
                                place.point
                                    ?.let { pt ->
                                        OpenIn.actions(
                                            LinkTarget(pt, place.name, place.osm, place.zoom),
                                            AppSettings(),
                                            fakeInstalled,
                                            fakeLinks,
                                        )
                                    }.orEmpty()
                            },
                            open = { action -> openedExternal += action },
                        )
                    }
                val slot =
                    rememberPlacePage(
                        places = places,
                        shown = ShownPlace(searchGeoPlace, SheetStop.Half, onClose = {}),
                        userLocation = GeoPoint(47.3769, 8.5417),
                        onSharePlace = null,
                        openIn = openIn,
                        writes = null,
                        photos = null,
                        photoLocationsPublic = false,
                        onWrite = { _, _ -> },
                        onSignInAgainForTypedPosts = null,
                        startDirections =
                            StartDirections { uri, to, _, _, _, _, _ ->
                                directedTo += uri to to
                            },
                        directions = null,
                        onAddToRoute = null,
                        onReportProblem = {},
                        onNotHere = null,
                        onOpenStreetView = {},
                        typedPosts = false,
                        typedPostsGrant = TypedPostsGrant.NotAllowed,
                        opening = false,
                        offlineMode = false,
                        onSheetMoved = {},
                    )
                Box(Modifier.fillMaxSize()) {
                    slot?.panel?.invoke(Modifier)
                }
            }
        }
        compose.waitForIdle()

        // Rule (a) stays strict: a search geo: link without a card has no map note target.
        compose.onNodeWithText("Report a map problem").assertDoesNotExist()

        // Rule (b) keeps Directions, Start here and Open in working from the link's own point.
        compose.onNodeWithText("Directions").assertIsDisplayed().performClick()
        assertEquals(listOf("geo:47.37,8.54?q=Test" to searchLinkPoint), directedTo)

        compose.onNodeWithContentDescription("More").assertIsDisplayed().performClick()
        compose.onNodeWithText("Start here").assertIsDisplayed()
        compose.onNodeWithText("Open in Google Maps (web)").assertIsDisplayed().performClick()
        assertEquals(
            listOf("https://example.invalid/GoogleMaps/47.37,8.54"),
            openedExternal.map { it.uri },
        )
        assertNull(directionsController?.chosenStart?.value)
    }
}
