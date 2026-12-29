package to.pubky.maps.map

import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.MockRequestHandleScope
import io.ktor.client.engine.mock.respond
import io.ktor.client.request.HttpRequestData
import io.ktor.client.request.HttpResponseData
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.IOException
import okio.Path.Companion.toPath
import to.pubky.maps.TestClock
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.KeptPubkyPlaces
import to.pubky.maps.place.FollowedPlaceSocial
import to.pubky.maps.place.FollowedPlaceSource
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.HttpPlaceData
import to.pubky.maps.place.KeptSocial
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.PlaceSocial
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.parseMapPlaces
import to.pubky.maps.search.PinakesCardShapes
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.readPinakesInfo
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import to.pubky.maps.write.readNames
import kotlin.coroutines.ContinuationInterceptor
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

private class AreaData : PlaceData {
    val asked = mutableListOf<Pair<GeoBox, String?>>()
    var down = false

    /** Cursors refused the first time they are asked, as Pinakes refuses one from before its restart. */
    val refusedOnce = mutableSetOf<String>()

    /** Asked before each answer: true makes Pinakes down from then on. */
    var goesDownAfter: () -> Boolean = { false }

    /** Pages served one after the other; past the end, an empty last page. */
    var pages: List<MapPlacesPage> =
        listOf(parseMapPlaces(FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }))

    override suspend fun placesIn(
        bbox: GeoBox,
        cursor: String?,
    ): SourceAnswer<MapPlacesPage> {
        asked += bbox to cursor
        if (!down && goesDownAfter()) down = true
        if (down || (cursor != null && refusedOnce.remove(cursor))) return SourceAnswer.Unreachable
        val index = cursor?.toInt() ?: 0
        return SourceAnswer.Answered(pages.getOrElse(index) { MapPlacesPage(emptyList(), null) }, "p")
    }

    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = error("not used")

    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("not used")

    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("not used")

    override suspend fun views(
        uris: List<String>,
        viewer: String?,
    ): SourceAnswer<List<ResourceView>> = error("not used")

    override suspend fun posts(
        resourceId: String,
        embeds: Boolean,
        skip: Int,
        limit: Int,
    ): SourceAnswer<List<PlacePost>> = error("not used")

    override suspend fun people(
        ids: List<String>,
        viewer: String?,
    ): SourceAnswer<List<PlacePerson>> = error("not used")
}

/** Pubky places kept for one offline area. */
private class KeptArea(
    val area: GeoBox,
    val places: List<MapPlace>,
) : KeptPubkyPlaces {
    val asked = mutableListOf<GeoBox>()

    override fun placesIn(
        box: GeoBox,
        limit: Long,
    ): List<MapPlace>? {
        asked += box
        val overlaps = area.west < box.east && area.east > box.west && area.south < box.north && area.north > box.south
        if (!overlaps) return null
        return places.filter { it.lat in box.south..box.north && it.lon in box.west..box.east }.take(limit.toInt())
    }

    override fun socialOf(uris: List<String>): KeptSocial? = error("not used")
}

class MapPlacesLayerTest {
    private val oldTown = GeoBox(west = 8.535, south = 47.365, east = 8.55, north = 47.375)

    private fun TestScope.layer(
        data: PlaceData,
        clock: Clock = TestClock(),
    ) = MapPlacesLayer(data, this, clock)

    @Test
    fun theViewGrownByHalfIsAskedOnce() =
        runTest {
            val data = AreaData()
            val layer = layer(data)
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(11, layer.state.value.places.size)
            assertFalse(layer.state.value.hidden)
            val asked = data.asked.single().first
            assertTrue(asked.contains(oldTown))
            // The view grown by half (8.5275..8.5575, 47.36..47.38), widened to the 1/16° grid.
            assertEquals(GeoBox(8.5, 47.3125, 8.5625, 47.375 + 0.0625), asked)
            // A small pan stays inside: no request.
            layer.onCameraIdle(oldTown.copy(west = oldTown.west + 0.002, east = oldTown.east + 0.002), zoom = 15.0)
            advanceUntilIdle()
            assertEquals(1, data.asked.size)
            // Leaving the area asks again.
            layer.onCameraIdle(GeoBox(8.6, 47.4, 8.62, 47.41), zoom = 15.0)
            advanceUntilIdle()
            assertEquals(2, data.asked.size)
        }

    @Test
    fun zoomedOutTheLayerHidesAndAsksNothing() =
        runTest {
            val data = AreaData()
            val layer = layer(data)
            layer.onCameraIdle(GeoBox(5.0, 45.0, 11.0, 48.0), zoom = 8.0)
            advanceUntilIdle()
            assertTrue(layer.state.value.hidden)
            assertEquals(0, data.asked.size)
        }

    @Test
    fun atMostTwoPagesThenZoomingInAsksAgain() =
        runTest {
            val one =
                parseMapPlaces(FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() })
            val data =
                AreaData().apply {
                    pages =
                        (0 until 3).map { i ->
                            MapPlacesPage(one.places.map { it.copy(uri = "${it.uri}#$i") }, cursor = (i + 1).toString())
                        }
                }
            val layer = layer(data)
            layer.onCameraIdle(oldTown, zoom = 13.0)
            advanceUntilIdle()
            assertEquals(listOf(null, "1"), data.asked.map { it.second })
            assertEquals(22, layer.state.value.places.size)
            assertTrue(layer.state.value.truncated)
            // Cut at the cap: two levels closer asks for the denser view.
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(4, data.asked.size)
        }

    @Test
    fun aCursorFromBeforePinakesRestartedAsksTheAreaAgainAndPinakesIsNotMissing() =
        runTest {
            val one =
                parseMapPlaces(FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() })
            val data =
                AreaData().apply {
                    pages =
                        (0 until 2).map { i ->
                            MapPlacesPage(one.places.map { it.copy(uri = "${it.uri}#$i") }, cursor = "1".takeIf { i == 0 })
                        }
                    refusedOnce += "1"
                }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, TestClock(), health = health)
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(listOf(null, "1", null, "1"), data.asked.map { it.second })
            assertEquals(22, layer.state.value.places.size)
            assertFalse(layer.state.value.truncated)
            assertEquals(emptySet<ServicePart>(), health.missing.value)
        }

    @Test
    fun everyPinakesGoneWhileAnAreaIsPagedIsAMissingPinakesAfterOneRestart() =
        runTest {
            val one =
                parseMapPlaces(FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() })
            val data =
                AreaData().apply {
                    pages =
                        (0 until 2).map { i ->
                            MapPlacesPage(one.places.map { it.copy(uri = "${it.uri}#$i") }, cursor = "1".takeIf { i == 0 })
                        }
                }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, TestClock(), health = health)
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            val shown = layer.state.value.places
            assertEquals(22, shown.size)
            // Pinakes stops answering after the first page of the next area.
            var answered = 0
            data.goesDownAfter = { ++answered > 1 }
            layer.onCameraIdle(GeoBox(8.6, 47.4, 8.62, 47.41), zoom = 15.0)
            advanceUntilIdle()
            // Page 0 answered, page 1 failed, area restarted (page 0 failed), then the grace retry failed too.
            assertEquals(listOf(null, "1", null, "1", null, null), data.asked.map { it.second })
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertEquals(shown, layer.state.value.places)
        }

    @Test
    fun anOldAnswerIsRefreshedAndAFailureKeepsWhatIsShown() =
        runTest {
            val clock = TestClock()
            val data = AreaData()
            val layer = layer(data, clock)
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            clock.now += 6.minutes
            data.down = true
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            // Initial attempt + grace retry both fail while keeping previously drawn places.
            assertEquals(3, data.asked.size)
            assertEquals(11, layer.state.value.places.size)
            // After a failure the next rest asks again.
            data.down = false
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(4, data.asked.size)
        }

    @Test
    fun aMissingPinakesIsReportedAndItsReturnToo() =
        runTest {
            val data = AreaData().apply { down = true }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, TestClock(), health = health)
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            data.down = false
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(emptySet<ServicePart>(), health.missing.value)
            assertEquals(11, layer.state.value.places.size)
        }

    @Test
    fun theMapsTryAgainAsksForTheLastViewAgain() =
        runTest {
            val data = AreaData().apply { down = true }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, TestClock(), health = health)
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            val askedBefore = data.asked.size
            data.down = false
            health.tryAgain()
            advanceUntilIdle()
            assertEquals(askedBefore + 1, data.asked.size)
            assertEquals(emptySet<ServicePart>(), health.missing.value)
            assertEquals(11, layer.state.value.places.size)
        }

    @Test
    fun theMapsTryAgainReasksTheLastViewWhenAFlightRestedAHairUnderMinZoom() =
        runTest {
            val data = AreaData().apply { down = true }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, TestClock(), health = health)
            // A flight to zoom 12 can rest a rounding error under 12.0 while MapLibre draws zoom-12 layers.
            layer.onCameraIdle(oldTown, zoom = MapPlacesLayer.MIN_ZOOM - 2e-9)
            advanceUntilIdle()
            assertFalse(layer.state.value.hidden)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            val askedBefore = data.asked.size
            data.down = false
            health.tryAgain()
            advanceUntilIdle()
            assertEquals(askedBefore + 1, data.asked.size)
            val expectedArea = oldTown.expandedBy(0.5).snappedOutward(MapPlacesLayer.GRID_DEGREES)
            assertEquals(expectedArea, data.asked.last().first)
            assertEquals(emptySet<ServicePart>(), health.missing.value)
            assertEquals(11, layer.state.value.places.size)
        }

    @Test
    fun theMapsTryAgainAsksWhetherPinakesAnswersFurtherOutThanTheLayer() =
        runTest {
            val data = AreaData().apply { down = true }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, TestClock(), health = health)
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            // Zoomed out to the country: the layer hides and asks nothing more.
            layer.onCameraIdle(GeoBox(west = 5.9, south = 45.8, east = 10.5, north = 47.8), zoom = 8.0)
            advanceUntilIdle()
            val askedBefore = data.asked.size
            health.tryAgain()
            assertEquals(setOf(ServicePart.Pinakes), health.retrying.value)
            advanceUntilIdle()
            // One small area at the view's centre, still down: missing, and no longer awaited.
            assertEquals(askedBefore + 1, data.asked.size)
            val (cell, cursor) = data.asked.last()
            assertEquals(null, cursor)
            assertTrue(cell.contains(GeoPoint(46.8, 8.2)) && cell.east - cell.west <= 2 * MapPlacesLayer.GRID_DEGREES)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertEquals(emptySet(), health.retrying.value)
            data.down = false
            health.tryAgain()
            advanceUntilIdle()
            assertEquals(emptySet<ServicePart>(), health.missing.value)
            assertTrue(layer.state.value.hidden, "an answer further out draws nothing")
        }

    @Test
    fun theMapsTryAgainAsksPinakesBeforeTheMapRestedAnywhere() =
        runTest {
            val data = AreaData()
            val health = ServiceHealth()
            MapPlacesLayer(data, this, TestClock(), health = health)
            // A link's card found no Pinakes; the map has not rested yet.
            health.failed(ServicePart.Pinakes)
            health.tryAgain()
            advanceUntilIdle()
            assertEquals(1, data.asked.size)
            assertEquals(emptySet<ServicePart>(), health.missing.value)
        }

    @Test
    fun withoutPinakesTheOfflineAreasKeptPlacesAreShown() =
        runTest {
            val data = AreaData().apply { down = true }
            val zurich = data.pages.single().places
            val kept = KeptArea(GeoBox(8.5, 47.3125, 8.5625, 47.4375), zurich + MapPlace("geo:47.5,8.7", "Far away", 47.5, 8.7, null, null))
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, TestClock(), health = health, offline = kept, io = StandardTestDispatcher(testScheduler))
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            // The asked area (the view grown by half on the grid), not the whole offline area.
            assertEquals(2, data.asked.size)
            assertEquals(data.asked.first().first, kept.asked.single())
            assertEquals(
                zurich.map { it.uri },
                layer.state.value.places
                    .map { it.uri },
            )
            assertEquals(kept.asked.single(), layer.state.value.area)
            assertFalse(layer.state.value.truncated)
            // The map still names Pinakes as missing, and the next rest asks it again.
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(3, data.asked.size)
        }

    @Test
    fun withoutPinakesOutsideTheOfflineAreasWhatIsShownStays() =
        runTest {
            val data = AreaData()
            val kept = KeptArea(GeoBox(7.4, 46.9, 7.5, 47.0), listOf(MapPlace("geo:46.95,7.45", "Bern", 46.95, 7.45, null, null)))
            val layer = MapPlacesLayer(data, this, TestClock(), offline = kept, io = StandardTestDispatcher(testScheduler))
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            data.down = true
            // A view a little further, outside the asked area, so it is asked again.
            layer.onCameraIdle(GeoBox(8.6, 47.4, 8.62, 47.41), zoom = 15.0)
            advanceUntilIdle()
            assertEquals(1, kept.asked.size)
            assertEquals(11, layer.state.value.places.size)
            assertEquals(GeoBox(8.5, 47.3125, 8.5625, 47.4375), layer.state.value.area)
        }

    @Test
    fun theLayerWaitsWhileTypedCoordinatesAreShown() {
        assertFalse(layerMayAsk(PlaceSource.Coordinates, movedByUserSinceShown = false))
        assertTrue(layerMayAsk(PlaceSource.Coordinates, movedByUserSinceShown = true))
        assertTrue(layerMayAsk(PlaceSource.Pinakes, movedByUserSinceShown = false))
        assertTrue(layerMayAsk(null, movedByUserSinceShown = false))
    }

    @Test
    fun areasSnapOutwardToTheGrid() {
        // A view centred on a typed point asks for a grid cell, whose centre is not the point.
        val asked = GeoBox(8.535, 47.365, 8.545, 47.375).snappedOutward(MapPlacesLayer.GRID_DEGREES)
        assertEquals(GeoBox(8.5, 47.3125, 8.5625, 47.375), asked)
        assertEquals(GeoBox(-180.0, -90.0, 180.0, 90.0), GeoBox(-179.99, -89.99, 179.99, 89.99).snappedOutward(0.0625))
    }

    @Test
    fun viewsOnOtherWorldCopiesAreWrapped() {
        assertEquals(GeoBox(8.5, 47.25, 8.75, 47.5), viewBox(368.5, 47.25, 368.75, 47.5))
        assertEquals(GeoBox(170.0, -10.0, 180.0, 10.0), viewBox(170.0, -10.0, 180.0, 10.0))
        assertEquals(GeoBox(-180.0, -90.0, 180.0, 90.0), viewBox(-200.0, -95.0, 300.0, 95.0))
        // Across the antimeridian there is no single box.
        assertNull(viewBox(175.0, 0.0, 185.0, 1.0))
    }

    @Test
    fun tileFeatureIdsNameOsmElements() {
        // OpenFreeMap's Zürich tile: the Kunsthaus museum, the Grossmünster, a café, a tram stop.
        assertEquals(OsmId(OsmType.Relation, 3768127), osmIdOfTileFeature(37681273))
        assertEquals(OsmId(OsmType.Way, 36916418), osmIdOfTileFeature(369164182))
        assertEquals(OsmId(OsmType.Node, 9201875603), osmIdOfTileFeature(92018756031))
        assertEquals(OsmId(OsmType.Node, 4878436673), osmIdOfTileFeature(48784366730))
        assertNull(osmIdOfTileFeature(12345678905))
        assertNull(osmIdOfTileFeature(3))
    }

    @Test
    fun aTappedPointOfInterestOpensByItsOsmLink() {
        val point = GeoPoint(47.3702, 8.548)
        val museum = tappedPlace(37681273, mapOf("name" to "Kunsthaus", "class" to "museum", "subclass" to "museum"), point)!!
        assertEquals("https://www.openstreetmap.org/relation/3768127", museum.uri)
        assertEquals("Museum", museum.category)
        assertEquals(PlaceSource.Map, museum.source)
        // OpenMapTiles groups OSM values under classes of its own; the value still names the place.
        val atm = tappedPlace(12345671, mapOf("name" to "UBS", "class" to "atm", "subclass" to "atm"), point)!!
        assertEquals("ATM", atm.category)
        val books = tappedPlace(12345681, mapOf("name" to "Orell Füssli", "class" to "library", "subclass" to "books"), point)!!
        assertEquals("Bookshop", books.category)
        val cafe = tappedPlace(12345691, mapOf("name" to "Schober", "class" to "cafe", "subclass" to "cafe"), point)!!
        assertEquals("Café", cafe.category)
        // It also puts shop values under classes of their own; they are shops, as search calls them.
        val clothes = tappedPlace(12345701, mapOf("name" to "Jelmoli", "class" to "clothing_store", "subclass" to "clothes"), point)!!
        assertEquals("Clothes shop", clothes.category)
        val bicycle = tappedPlace(12345711, mapOf("name" to "Velo Lade", "class" to "bicycle", "subclass" to "bicycle"), point)!!
        assertEquals("Bicycle shop", bicycle.category)
        val wine = tappedPlace(12345721, mapOf("name" to "Riegger", "class" to "alcohol_shop", "subclass" to "wine"), point)!!
        assertEquals("Wine shop", wine.category)
        val parts = tappedPlace(12345731, mapOf("name" to "Auto Teile", "class" to "car", "subclass" to "car_parts"), point)!!
        assertEquals("Car parts shop", parts.category)
        // A value OpenMapTiles takes from another key too goes by its class: an office of a charity is no shop.
        val office = tappedPlace(12345741, mapOf("name" to "Caritas", "class" to "office", "subclass" to "charity"), point)!!
        assertEquals("Charity", office.category)
        val charityShop = tappedPlace(12345751, mapOf("name" to "Caritas Laden", "class" to "shop", "subclass" to "charity"), point)!!
        assertEquals("Charity shop", charityShop.category)
        // Shortbread (VersaTiles) names the kind by its OSM key.
        val school = tappedPlace(273068472, mapOf("name" to "Rämibühl", "amenity" to "school"), point)!!
        assertEquals("School", school.category)
        assertEquals(OsmId(OsmType.Way, 27306847), school.osm)
        assertNull(tappedPlace(37681273, emptyMap(), point))
        assertNull(tappedPlace(null, mapOf("name" to "x"), point))
    }

    @Test
    fun withoutPinakesFollowedHomeserversSupplyPlacesAndCombineWithOfflineAreas() =
        runTest {
            val followedPlace = MapPlace("geo:47.375,8.542?q=Spot", "Spot", 47.375, 8.542, null, null)
            val followed =
                object : FollowedPlaceSource {
                    val asked = mutableListOf<GeoBox>()

                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> =
                        SourceAnswer.Answered(
                            FollowedPlaceSocial(PlaceSocial(emptyList(), emptyList(), 0, 0), emptyList(), emptyMap()),
                            "h",
                        )

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> {
                        asked += area
                        return SourceAnswer.Answered(listOf(followedPlace), "h")
                    }
                }
            val data = AreaData().apply { down = true }
            val health = ServiceHealth()
            // Signed out: followed homeservers are not asked.
            val signedOut = MapPlacesLayer(data, this, TestClock(), health = health, followed = followed, viewer = { null })
            signedOut.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertTrue(followed.asked.isEmpty())
            assertNull(signedOut.state.value.fallback)

            // Signed in, no offline areas: followed fallback only.
            val signedIn = MapPlacesLayer(data, this, TestClock(), health = health, followed = followed, viewer = { "me" })
            signedIn.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(1, followed.asked.size)
            assertEquals(
                listOf("geo:47.375,8.542?q=Spot"),
                signedIn.state.value.places
                    .map { it.uri },
            )
            assertEquals(MapPlacesFallback.Followed, signedIn.state.value.fallback)

            // Signed in with offline areas: combined distinct places and FollowedAndOffline.
            val kept = KeptArea(GeoBox(8.5, 47.3125, 8.5625, 47.4375), data.pages.single().places)
            val combined =
                MapPlacesLayer(
                    data,
                    this,
                    TestClock(),
                    health = health,
                    offline = kept,
                    io = StandardTestDispatcher(testScheduler),
                    followed = followed,
                    viewer = { "me" },
                )
            combined.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(12, combined.state.value.places.size)
            assertEquals(MapPlacesFallback.FollowedAndOffline, combined.state.value.fallback)
        }

    @Test
    fun keptPlacesShowImmediatelyBeforeFollowedHomeserversAnswer() =
        runTest {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            val followedPlace = MapPlace("geo:47.375,8.542?q=Spot", "Spot", 47.375, 8.542, null, null)
            val followed =
                object : FollowedPlaceSource {
                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> =
                        SourceAnswer.Answered(
                            FollowedPlaceSocial(PlaceSocial(emptyList(), emptyList(), 0, 0), emptyList(), emptyMap()),
                            "h",
                        )

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> {
                        gate.await()
                        return SourceAnswer.Answered(listOf(followedPlace), "h")
                    }
                }
            val data = AreaData().apply { down = true }
            val kept = KeptArea(GeoBox(8.5, 47.3125, 8.5625, 47.4375), data.pages.single().places)
            val layer =
                MapPlacesLayer(
                    data,
                    this,
                    TestClock(),
                    offline = kept,
                    io = StandardTestDispatcher(testScheduler),
                    followed = followed,
                    viewer = { "me" },
                )
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceTimeBy(2.seconds)
            testScheduler.runCurrent()
            // Kept offline places are shown right away while the followed homeserver scan is still waiting.
            assertEquals(11, layer.state.value.places.size)
            assertEquals(MapPlacesFallback.OfflineAreas, layer.state.value.fallback)

            gate.complete(Unit)
            advanceUntilIdle()
            assertEquals(12, layer.state.value.places.size)
            assertEquals(MapPlacesFallback.FollowedAndOffline, layer.state.value.fallback)
        }

    @Test
    fun keepsAlreadyShownFollowedPlacesInViewWhileReaskingAfterCameraMove() =
        runTest {
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            var blockSecondLookup = false
            val insideBoth = MapPlace("geo:47.375,8.542?q=Both", "Both", 47.375, 8.542, null, null)
            val onlySecond = MapPlace("geo:47.380,8.545?q=Next", "Next", 47.380, 8.545, null, null)
            val followed =
                object : FollowedPlaceSource {
                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> =
                        SourceAnswer.Answered(
                            FollowedPlaceSocial(PlaceSocial(emptyList(), emptyList(), 0, 0), emptyList(), emptyMap()),
                            "h",
                        )

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> {
                        if (blockSecondLookup) {
                            gate.await()
                            return SourceAnswer.Answered(listOf(insideBoth, onlySecond), "h")
                        }
                        return SourceAnswer.Answered(listOf(insideBoth), "h")
                    }
                }
            val data = AreaData().apply { down = true }
            val kept = KeptArea(GeoBox(8.5, 47.3125, 8.5625, 47.4375), data.pages.single().places)
            val layer =
                MapPlacesLayer(
                    data,
                    this,
                    TestClock(),
                    offline = kept,
                    io = StandardTestDispatcher(testScheduler),
                    followed = followed,
                    viewer = { "me" },
                )
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(12, layer.state.value.places.size)
            assertEquals(MapPlacesFallback.FollowedAndOffline, layer.state.value.fallback)

            // Pan to a nearby view outside asked.area while blocking the new followed scan: insideBoth stays visible with no blink.
            blockSecondLookup = true
            val panned = GeoBox(oldTown.west + 0.02, oldTown.south + 0.02, oldTown.east + 0.02, oldTown.north + 0.02)
            layer.onCameraIdle(panned, zoom = 15.0)
            testScheduler.runCurrent()
            val whileAsking = layer.state.value.places
            assertTrue(whileAsking.any { it.uri == insideBoth.uri })
            assertTrue(whileAsking.size > 1)
            assertEquals(MapPlacesFallback.FollowedAndOffline, layer.state.value.fallback)

            gate.complete(Unit)
            advanceUntilIdle()
            val afterScan = layer.state.value.places
            assertTrue(afterScan.any { it.uri == insideBoth.uri })
            assertTrue(afterScan.any { it.uri == onlySecond.uri })
            assertEquals(whileAsking.size + 1, afterScan.size)
            assertEquals(MapPlacesFallback.FollowedAndOffline, layer.state.value.fallback)
        }

    private fun TestScope.schedulerClock(): Clock =
        object : Clock {
            override fun now(): Instant = Instant.fromEpochMilliseconds(1_795_500_000_000L + testScheduler.currentTime)
        }

    private fun TestScope.testDispatcher(): CoroutineDispatcher =
        (coroutineContext[ContinuationInterceptor] as? CoroutineDispatcher) ?: StandardTestDispatcher(testScheduler)

    private fun TestScope.mockHttpClient(handler: suspend MockRequestHandleScope.(HttpRequestData) -> HttpResponseData): HttpClient {
        val testDispatcher = testDispatcher()
        return HttpClient(MockEngine) {
            engine {
                dispatcher = testDispatcher
                addHandler(handler)
            }
        }
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun rateLimit429Then200RecoversAutomaticallyAfterRetryAfterWithoutOutageAndKeepsPlaces() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            var calls = 0
            var rateLimitNext = false
            val client =
                mockHttpClient {
                    calls++
                    if (rateLimitNext) {
                        rateLimitNext = false
                        respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "10"))
                    } else {
                        respond(fixture, HttpStatusCode.OK, json)
                    }
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { listOf("https://pinakes.example.org") },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)

            // First view loads places onto the map.
            layer.onCameraIdle(oldTown, zoom = 15.0)
            runCurrent()
            assertEquals(11, layer.state.value.places.size)
            assertEquals(1, calls)

            // Next view gets 429 (Retry-After: 10), then 200 after the wait.
            rateLimitNext = true
            layer.onCameraIdle(GeoBox(8.6, 47.4, 8.62, 47.41), zoom = 15.0)
            runCurrent()
            // Still cooling down: existing places remain on the map, zero notice, no premature retry.
            assertEquals(2, calls)
            assertEquals(11, layer.state.value.places.size)
            assertEquals(emptySet(), health.missing.value)
            assertFalse(layer.state.value.unreachable)

            advanceTimeBy(9.seconds)
            runCurrent()
            assertEquals(2, calls)
            assertEquals(emptySet(), health.missing.value)

            // Right when Retry-After passes, Pinakes is asked again and returns 200.
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(3, calls)
            assertEquals(11, layer.state.value.places.size)
            assertEquals(emptySet(), health.missing.value)
            assertFalse(layer.state.value.unreachable)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun oneTimeoutThen200RecoversAutomaticallyAfterShortBackoffWithoutOutage() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            var calls = 0
            var failNext = false
            val client =
                mockHttpClient {
                    calls++
                    if (failNext) {
                        failNext = false
                        throw IOException("timed out")
                    }
                    respond(fixture, HttpStatusCode.OK, json)
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { listOf("https://pinakes.example.org") },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)

            layer.onCameraIdle(oldTown, zoom = 15.0)
            runCurrent()
            assertEquals(11, layer.state.value.places.size)

            failNext = true
            layer.onCameraIdle(GeoBox(8.6, 47.4, 8.62, 47.41), zoom = 15.0)
            runCurrent()
            assertEquals(2, calls)
            assertEquals(11, layer.state.value.places.size)
            assertEquals(emptySet(), health.missing.value)
            assertFalse(layer.state.value.unreachable)

            // Before 2 s short backoff completes, no extra attempt yet and no notice shown.
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(2, calls)
            assertEquals(emptySet(), health.missing.value)

            // After 2 s backoff, retry fires and succeeds with no outage ever reported.
            advanceTimeBy(1.seconds)
            runCurrent()
            assertEquals(3, calls)
            assertEquals(11, layer.state.value.places.size)
            assertEquals(emptySet(), health.missing.value)
            assertFalse(layer.state.value.unreachable)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun downForGoodReportsOutageKeepsExistingPlacesAndRecoversByItselfWhenServerReturns() =
        runTest {
            val clock = schedulerClock()
            val data = AreaData()
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)
            val online = MutableStateFlow(true)
            val started = MutableStateFlow(true)
            backgroundScope.launch {
                retryUnavailablePinakes(
                    layer = layer,
                    online = online,
                    started = started,
                    pinakesRetryAt = data::pinakesRetryAt,
                    clock = clock,
                )
            }

            // Load initial places onto the map.
            layer.onCameraIdle(oldTown, zoom = 15.0)
            runCurrent()
            val initialPlaces = layer.state.value.places
            assertEquals(11, initialPlaces.size)

            // Move to another area where Pinakes stays down across both attempts.
            data.down = true
            layer.onCameraIdle(GeoBox(8.6, 47.4, 8.62, 47.41), zoom = 15.0)
            runCurrent()
            assertEquals(emptySet(), health.missing.value, "first failure alone must not report an outage")
            assertEquals(initialPlaces, layer.state.value.places)

            // Grace retry at +2 s also fails -> now Pinakes notice is shown while existing places stay.
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertTrue(layer.state.value.unreachable)
            assertEquals(initialPlaces, layer.state.value.places)

            // Background retries run after 5 s (still down) and 15 s (server returns 200) without moving the map.
            val beforeRecovery = data.asked.size
            advanceTimeBy(5.seconds)
            runCurrent()
            assertEquals(beforeRecovery + 1, data.asked.size)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            data.down = false
            advanceTimeBy(15.seconds)
            runCurrent()
            assertEquals(beforeRecovery + 2, data.asked.size)
            assertEquals(emptySet(), health.missing.value)
            assertFalse(layer.state.value.unreachable)
            assertEquals(11, layer.state.value.places.size)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun offlineAsksNothingCancelsPendingRetryAndResumesOnline() =
        runTest {
            val clock = schedulerClock()
            val data = AreaData()
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)

            // Offline idle: zero HTTP calls, zero failure notices.
            layer.onCameraIdle(oldTown, zoom = 15.0, online = false)
            advanceUntilIdle()
            assertEquals(0, data.asked.size)
            assertEquals(emptySet(), health.missing.value)
            assertFalse(layer.state.value.unreachable)

            // Back online, initial attempt fails -> waiting 2 s grace retry, then offline hits mid-wait.
            data.down = true
            layer.onCameraIdle(oldTown, zoom = 15.0, online = true)
            runCurrent()
            assertEquals(1, data.asked.size)
            layer.setOnline(false)
            advanceTimeBy(120.seconds)
            runCurrent()
            assertEquals(1, data.asked.size, "going offline cancels pending grace retry")
            assertEquals(emptySet(), health.missing.value)
            assertFalse(layer.state.value.unreachable)

            // Returning online fetches cleanly.
            data.down = false
            layer.setOnline(true)
            advanceUntilIdle()
            assertEquals(2, data.asked.size)
            assertEquals(11, layer.state.value.places.size)
            assertEquals(emptySet(), health.missing.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tryAgainDuringRateLimitWaitMarksBusyWithoutSkippingSilentFailureAndClearsOnRecovery() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            var calls = 0
            var returnRateLimit = true
            val client =
                mockHttpClient {
                    calls++
                    if (returnRateLimit) {
                        respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30"))
                    } else {
                        respond(fixture, HttpStatusCode.OK, json)
                    }
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { listOf("https://pinakes.example.org") },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)
            val online = MutableStateFlow(true)
            val started = MutableStateFlow(true)
            backgroundScope.launch {
                retryUnavailablePinakes(
                    layer = layer,
                    online = online,
                    started = started,
                    pinakesRetryAt = data::pinakesRetryAt,
                    clock = clock,
                )
            }

            // Load initial places onto the map (note: using scheduler-bound decodeDispatcher).
            val panBox = GeoBox(8.6, 47.4, 8.62, 47.41)
            layer.onCameraIdle(panBox, zoom = 15.0)
            runCurrent()
            assertEquals(1, calls)
            assertEquals(emptySet(), health.missing.value)

            advanceTimeBy(30.seconds)
            runCurrent()
            assertEquals(2, calls)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            // User taps Try again 5 s into the Retry-After window: zero extra HTTP calls, busy flag set.
            advanceTimeBy(5.seconds)
            runCurrent()
            health.tryAgain()
            runCurrent()
            assertEquals(2, calls)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(setOf(ServicePart.Pinakes), health.busy.value)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            // Once Retry-After finishes (25 s left) and Pinakes recovers with 200, missing and busy clear by themselves.
            returnRateLimit = false
            advanceTimeBy(25.seconds)
            runCurrent()
            assertEquals(3, calls)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(emptySet(), health.busy.value)
            assertFalse(layer.state.value.unreachable)
            assertEquals(11, layer.state.value.places.size)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun panningWithinMaxAgeUsesAreaCacheAndColdStartPlusOneMinutePanningStaysWellUnderRateLimit() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val infoJson = """{"version":"0.2.0","api_shape":2,"limits":{"lookup":500,"search_page":500},"resolves":["osm","web"]}"""
            val bboxJson = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            val lookupJson = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-lookup-zurich.json".toPath()) { readUtf8() }
            val requests = mutableListOf<String>()
            val client =
                mockHttpClient { request ->
                    requests += "${request.method.value} ${request.url.encodedPath}"
                    when (request.url.encodedPath) {
                        "/v1/info" -> respond(infoJson, HttpStatusCode.OK, json)
                        "/v1/resources/lookup" -> respond(lookupJson, HttpStatusCode.OK, json)
                        "/v1/search" -> respond(bboxJson, HttpStatusCode.OK, json)
                        else -> respond("{}", HttpStatusCode.NotFound, json)
                    }
                }
            val pinakesUrl = "https://pinakes.example.org"
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { listOf(pinakesUrl) },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )

            // Cold start with signed-in tags already settled or newly checked in a batch + /v1/info + initial map.
            val shapes = PinakesCardShapes()
            backgroundScope.launch {
                shapes.follow(MutableStateFlow(listOf(pinakesUrl))) { server -> readPinakesInfo(client, server) }
            }
            val cards =
                object : to.pubky.maps.write.PlaceCards {
                    override suspend fun card(place: String) = data.card(listOf(place))

                    override suspend fun cards(places: List<String>) =
                        when (val a = data.cards(places)) {
                            is SourceAnswer.Answered -> {
                                SourceAnswer.Answered(
                                    to.pubky.maps.write
                                        .settledCards(places, a.value),
                                    a.server,
                                )
                            }

                            SourceAnswer.Unreachable -> {
                                SourceAnswer.Unreachable
                            }
                        }
                }
            readNames(
                listOf(
                    "https://www.openstreetmap.org/node/10297992469",
                    "https://www.openstreetmap.org/node/270803095",
                ),
                cards,
            )

            val layer = MapPlacesLayer(data, this, clock)
            val boxes =
                (0 until 6).map { idx ->
                    val lon = 8.535 + idx * 0.10
                    GeoBox(west = lon, south = 47.365, east = lon + 0.015, north = 47.375)
                }

            // 1 minute of active panning across 6 distinct grid areas plus 12 revisits and zooms.
            for (step in 0 until 18) {
                val target = boxes[step % boxes.size]
                layer.onCameraIdle(target, zoom = if (step % 3 == 0) 14.0 else 15.5)
                runCurrent()
                advanceTimeBy(3.seconds)
            }
            advanceUntilIdle()

            // Only 1 info + 1 lookup + 6 unique /v1/search areas (all 12 revisits hit cache).
            val searchRequests = requests.count { it == "GET /v1/search" }
            assertEquals(6, searchRequests, "revisited areas must reuse cache cleanly; requests=$requests")
            assertTrue(requests.size < 20 && requests.size < 120, "cold start + 1 min panning requests=${requests.size}: $requests")
        }

    @Test
    fun hidePreservesExternalPinakesOutageAndTryAgainProbesWhileHidden() =
        runTest {
            val data = AreaData().apply { down = true }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, TestClock(), health = health)
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            // An opened map link also reported Pinakes missing (default reporter = ServicePart.Pinakes).
            health.failed(ServicePart.Pinakes)
            layer.hide()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value, "hiding the layer must keep external Pinakes outages")

            // Tapping Try again while the layer is off still probes Pinakes and clears the outage once answered.
            data.down = false
            val askedBefore = data.asked.size
            health.tryAgain()
            advanceUntilIdle()
            assertEquals(askedBefore + 1, data.asked.size)
            assertEquals(emptySet(), health.missing.value)
            assertTrue(layer.state.value.hidden)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cacheHitCancelsInFlightFetchForDifferentArea() =
        runTest {
            val clock = schedulerClock()
            val areaB = GeoBox(8.6, 47.4, 8.62, 47.41)
            val gateB = kotlinx.coroutines.CompletableDeferred<SourceAnswer<MapPlacesPage>>()
            val fixture =
                FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) {
                    readUtf8()
                }
            val zurichPage = parseMapPlaces(fixture)
            val data =
                object : PlaceData {
                    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = error("not used")

                    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("not used")

                    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("not used")

                    override suspend fun placesIn(
                        bbox: GeoBox,
                        cursor: String?,
                    ): SourceAnswer<MapPlacesPage> =
                        if (bbox.contains(oldTown)) {
                            SourceAnswer.Answered(zurichPage, "p")
                        } else {
                            gateB.await()
                        }

                    override suspend fun views(
                        uris: List<String>,
                        viewer: String?,
                    ): SourceAnswer<List<ResourceView>> = error("not used")

                    override suspend fun posts(
                        resourceId: String,
                        embeds: Boolean,
                        skip: Int,
                        limit: Int,
                    ): SourceAnswer<List<PlacePost>> = error("not used")

                    override suspend fun people(
                        ids: List<String>,
                        viewer: String?,
                    ): SourceAnswer<List<PlacePerson>> = error("not used")
                }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)

            layer.onCameraIdle(oldTown, zoom = 15.0)
            runCurrent()
            val areaA = layer.state.value.area
            assertEquals(11, layer.state.value.places.size)

            // Pan to area B (in flight), then immediately pan back into cached area A.
            layer.onCameraIdle(areaB, zoom = 15.0)
            runCurrent()
            layer.onCameraIdle(oldTown, zoom = 15.0)
            runCurrent()

            // Area B later fails: cancelled by the cache hit so area A stays drawn with no outage.
            gateB.complete(SourceAnswer.Unreachable)
            advanceUntilIdle()
            assertEquals(areaA, layer.state.value.area)
            assertEquals(11, layer.state.value.places.size)
            assertFalse(layer.state.value.unreachable)
            assertEquals(emptySet(), health.missing.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun setServersClearsRateLimitAndReasksNewServerWithoutMovingMap() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            var currentServers = listOf("https://old.example.org")
            val hits = mutableListOf<String>()
            val client =
                mockHttpClient { request ->
                    hits += request.url.host
                    if (request.url.host == "old.example.org") {
                        respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "60"))
                    } else {
                        respond(fixture, HttpStatusCode.OK, json)
                    }
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { currentServers },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)

            layer.onCameraIdle(oldTown, zoom = 15.0, servers = currentServers)
            runCurrent()
            advanceTimeBy(60.seconds)
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertEquals(listOf("old.example.org", "old.example.org"), hits)

            // Switching servers in Settings clears old cooldowns/cache and asks the new server immediately.
            currentServers = listOf("https://fresh.example.org")
            layer.setServers(currentServers)
            runCurrent()
            assertEquals(listOf("old.example.org", "old.example.org", "fresh.example.org"), hits)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(11, layer.state.value.places.size)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun panDuringActive429OutageShowsFallbackImmediatelyAndBackground429KeepsBusy() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            val boxB = GeoBox(8.6, 47.4, 8.62, 47.41)
            val keptPlace = MapPlace("geo:47.405,8.61?q=Kept", "Kept", 47.405, 8.61, null, null)
            val kept = KeptArea(GeoBox(8.55, 47.35, 8.68, 47.45), listOf(keptPlace))
            var calls = 0
            var return429 = true
            val client =
                mockHttpClient {
                    calls++
                    if (return429) {
                        respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30"))
                    } else {
                        respond(fixture, HttpStatusCode.OK, json)
                    }
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { listOf("https://pinakes.example.org") },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer =
                MapPlacesLayer(
                    data,
                    this,
                    clock,
                    health = health,
                    offline = kept,
                    io = StandardTestDispatcher(testScheduler),
                )
            backgroundScope.launch {
                retryUnavailablePinakes(
                    layer = layer,
                    online = MutableStateFlow(true),
                    started = MutableStateFlow(true),
                    pinakesRetryAt = data::pinakesRetryAt,
                    clock = clock,
                )
            }

            // Trigger 429 outage at oldTown.
            layer.onCameraIdle(oldTown, zoom = 15.0)
            runCurrent()
            advanceTimeBy(30.seconds)
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertEquals(2, calls)

            // User taps Try again during cooldown -> marked busy.
            health.tryAgain()
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.busy.value)

            // Background retry at +30 s hits another 429 -> stays busy rather than reverting to "Still no answer".
            advanceTimeBy(30.seconds)
            runCurrent()
            assertEquals(3, calls)
            assertEquals(setOf(ServicePart.Pinakes), health.busy.value)

            // Panning to boxB during an active 429 outage shows offline fallback immediately (zero 30 s block).
            layer.onCameraIdle(boxB, zoom = 15.0)
            runCurrent()
            assertEquals(3, calls)
            assertEquals(
                listOf("geo:47.405,8.61?q=Kept"),
                layer.state.value.places
                    .map { it.uri },
            )
            assertEquals(MapPlacesFallback.OfflineAreas, layer.state.value.fallback)

            // Once Retry-After finishes and Pinakes recovers, notice and busy clear without panning.
            return429 = false
            advanceTimeBy(30.seconds)
            runCurrent()
            assertEquals(4, calls)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(emptySet(), health.busy.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun offlineDoesNotScanFollowedHomeservers() =
        runTest {
            val clock = schedulerClock()
            val data = AreaData()
            val followedCalls = mutableListOf<GeoBox>()
            val followed =
                object : FollowedPlaceSource {
                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> = error("not used")

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> {
                        followedCalls += area
                        return SourceAnswer.Answered(emptyList(), "homeservers")
                    }

                    override suspend fun confirmationsOf(
                        postUris: Set<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<to.pubky.maps.place.FollowedConfirmations> = error("not used")
                }
            val layer = MapPlacesLayer(data, this, clock, followed = followed, viewer = { "me" })

            layer.onCameraIdle(oldTown, zoom = 15.0, online = false)
            advanceUntilIdle()
            layer.onCameraIdle(oldTown, zoom = 15.0, online = true)
            runCurrent()
            layer.setOnline(false)
            advanceUntilIdle()

            assertEquals(0, followedCalls.size, "offline mode / disconnected must not query followed homeservers")
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun backgroundOutageRetriesKeepFollowedCooldownWhileUserTryAgainForcesScan() =
        runTest {
            val clock = schedulerClock()
            val data = AreaData().apply { down = true }
            val health = ServiceHealth()
            val forceFlags = mutableListOf<Boolean>()
            val followedPlace = MapPlace("geo:47.375,8.542?q=Spot", "Spot", 47.375, 8.542, null, null)
            val followed =
                object : FollowedPlaceSource {
                    override suspend fun socialOf(
                        links: List<String>,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<FollowedPlaceSocial> = error("not used")

                    override suspend fun placesIn(
                        area: GeoBox,
                        viewer: String,
                        force: Boolean,
                    ): SourceAnswer<List<MapPlace>> {
                        forceFlags += force
                        return SourceAnswer.Answered(listOf(followedPlace), "homeservers")
                    }
                }
            val layer = MapPlacesLayer(data, this, clock, health = health, followed = followed, viewer = { "me" })
            backgroundScope.launch {
                retryUnavailablePinakes(
                    layer = layer,
                    online = MutableStateFlow(true),
                    started = MutableStateFlow(true),
                    pinakesRetryAt = data::pinakesRetryAt,
                    clock = clock,
                )
            }

            // Initial outage (attempt 1 + 2 s grace retry) reads followed places with force=false.
            layer.onCameraIdle(oldTown, zoom = 15.0)
            runCurrent()
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertEquals(listOf(false), forceFlags)

            // Scheduled background retries at +5 s and +15 s re-ask Pinakes but keep force=false for followed homeservers.
            val askedBeforeBg = data.asked.size
            advanceTimeBy(5.seconds)
            runCurrent()
            assertEquals(askedBeforeBg + 1, data.asked.size)
            assertEquals(listOf(false, false), forceFlags)

            advanceTimeBy(15.seconds)
            runCurrent()
            assertEquals(askedBeforeBg + 2, data.asked.size)
            assertEquals(listOf(false, false, false), forceFlags)

            // Explicit user Try again forces a fresh followed-homeserver scan (force=true).
            health.tryAgain()
            runCurrent()
            assertEquals(askedBeforeBg + 3, data.asked.size)
            assertEquals(listOf(false, false, false, true), forceFlags)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun leavingScreenCancelsPendingGraceAndRateLimitWaitsAndResumesOnReturn() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            var mode = "io_fail"
            var calls = 0
            val client =
                mockHttpClient {
                    calls++
                    when (mode) {
                        "io_fail" -> throw IOException("timed out")
                        "429" -> respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "10"))
                        else -> respond(fixture, HttpStatusCode.OK, json)
                    }
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { listOf("https://pinakes.example.org") },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)
            val started = MutableStateFlow(true)
            backgroundScope.launch {
                retryUnavailablePinakes(
                    layer = layer,
                    online = MutableStateFlow(true),
                    started = started,
                    pinakesRetryAt = data::pinakesRetryAt,
                    clock = clock,
                )
            }

            // Part A: first failure schedules 2 s grace retry; leaving the screen before 2 s cancels it.
            layer.onCameraIdle(oldTown, zoom = 15.0)
            runCurrent()
            assertEquals(1, calls)
            started.value = false
            runCurrent()
            advanceTimeBy(120.seconds)
            runCurrent()
            assertEquals(1, calls, "2 s grace retry must not fire after leaving the map")
            assertEquals(emptySet(), health.missing.value)

            // Returning to the map resumes cleanly (here hitting a 429 cooldown).
            mode = "429"
            started.value = true
            runCurrent()
            assertEquals(2, calls)

            // Part B: leaving during a 429 Retry-After wait cancels the post-cooldown retry while off-screen.
            started.value = false
            runCurrent()
            advanceTimeBy(30.seconds)
            runCurrent()
            assertEquals(2, calls, "Retry-After delayed retry must not fire after leaving the map")

            // Returning to the map after cooldown expired fetches immediately.
            mode = "ok"
            started.value = true
            runCurrent()
            assertEquals(3, calls)
            assertEquals(11, layer.state.value.places.size)
            assertEquals(emptySet(), health.missing.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun setServersWhileLayerIsHiddenDoesNotProbePinakes() =
        runTest {
            val data = AreaData()
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, TestClock(), health = health)

            layer.onCameraIdle(oldTown, zoom = 15.0, servers = listOf("https://old.example.org"))
            advanceUntilIdle()
            assertEquals(1, data.asked.size)

            layer.hide()
            // External Pinakes outage (e.g. from an opened link) while Pubky places layer is switched off.
            health.failed(ServicePart.Pinakes)

            layer.setServers(listOf("https://fresh.example.org"))
            advanceUntilIdle()
            assertEquals(1, data.asked.size, "editing servers while Pubky places is off must not probe Pinakes")
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            // Explicit user Try again while hidden still probes Pinakes and clears the outage on success.
            health.tryAgain()
            advanceUntilIdle()
            assertEquals(2, data.asked.size)
            assertEquals(emptySet(), health.missing.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun hidingLayerClearsBusyCooldownEvenWhenExternalPinakesOutageRemains() =
        runTest {
            val clock = schedulerClock()
            val client =
                mockHttpClient {
                    respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30"))
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { listOf("https://pinakes.example.org") },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)

            // Map layer hits 429 outage (still cooling down).
            layer.onCameraIdle(oldTown, zoom = 15.0)
            runCurrent()
            advanceTimeBy(30.seconds)
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            // An opened link also reports Pinakes missing, and user taps Try again -> busy set.
            health.failed(ServicePart.Pinakes)
            health.tryAgain()
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.busy.value)

            // Switching off the Pubky places layer keeps the link outage but clears the layer's busy flag.
            layer.hide()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertEquals(emptySet(), health.busy.value)

            // Try again while hidden does not mark Pinakes busy when no layer retry loop is running.
            health.tryAgain()
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertEquals(emptySet(), health.busy.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun setServersWhileOffScreenDefersRefreshUntilMapReturns() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            var servers = listOf("https://old.example.org")
            val hits = mutableListOf<String>()
            val client =
                mockHttpClient { request ->
                    hits += request.url.host
                    if (request.url.host == "old.example.org") {
                        respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "60"))
                    } else {
                        respond(fixture, HttpStatusCode.OK, json)
                    }
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { servers },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)

            layer.onCameraIdle(oldTown, zoom = 15.0, servers = servers)
            runCurrent()
            advanceTimeBy(60.seconds)
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertEquals(listOf("old.example.org", "old.example.org"), hits)

            // User leaves the map for Settings and edits the Pinakes list: no request goes out off-screen.
            layer.setOnScreen(false)
            servers = listOf("https://fresh.example.org")
            layer.setServers(servers)
            runCurrent()
            assertEquals(listOf("old.example.org", "old.example.org"), hits)

            // Returning to the map immediately asks the new server and recovers.
            layer.setOnScreen(true)
            runCurrent()
            assertEquals(listOf("old.example.org", "old.example.org", "fresh.example.org"), hits)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(11, layer.state.value.places.size)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tryAgainDuringExternal429WhileZoomedOutStartsBackgroundRecoveryAndClearsBusyAfterCooldown() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            var calls = 0
            var return429 = true
            val client =
                mockHttpClient {
                    calls++
                    if (return429) {
                        respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "30"))
                    } else {
                        respond(fixture, HttpStatusCode.OK, json)
                    }
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { listOf("https://pinakes.example.org") },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)
            backgroundScope.launch {
                retryUnavailablePinakes(
                    layer = layer,
                    online = MutableStateFlow(true),
                    started = MutableStateFlow(true),
                    pinakesRetryAt = data::pinakesRetryAt,
                    clock = clock,
                )
            }

            // Map rests zoomed out so layer itself has not flagged pinakesMissing yet.
            layer.onCameraIdle(oldTown, zoom = 8.0)
            runCurrent()
            assertEquals(0, calls)

            // Another Pinakes caller (e.g. a place card) hits 429 and an opened link reports Pinakes missing.
            assertEquals(SourceAnswer.Unreachable, data.card(listOf("https://www.openstreetmap.org/node/1")))
            assertEquals(1, calls)
            health.failed(ServicePart.Pinakes)

            // User taps Try again during the 30 s cooldown: marked busy without calling the cooling server.
            health.tryAgain()
            runCurrent()
            assertEquals(1, calls)
            assertEquals(setOf(ServicePart.Pinakes), health.busy.value)
            assertTrue(layer.pinakesMissing.value, "Try again hitting 429 cooldown must start background recovery")

            // Once Retry-After finishes and Pinakes answers, background recovery clears missing and busy.
            return429 = false
            advanceTimeBy(30.seconds)
            runCurrent()
            assertEquals(2, calls)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(emptySet(), health.busy.value)
            assertFalse(layer.pinakesMissing.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun setServersWhileOffScreenAtLowZoomDefersProbeUntilMapReturns() =
        runTest {
            val clock = schedulerClock()
            val json = headersOf(HttpHeaders.ContentType, "application/json")
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            var servers = listOf("https://old.example.org")
            val hits = mutableListOf<String>()
            val client =
                mockHttpClient { request ->
                    hits += request.url.host
                    if (request.url.host == "old.example.org") {
                        respond("", HttpStatusCode.TooManyRequests, headersOf(HttpHeaders.RetryAfter, "60"))
                    } else {
                        respond(fixture, HttpStatusCode.OK, json)
                    }
                }
            val data =
                HttpPlaceData(
                    client = client,
                    pinakesServers = { servers },
                    nexusServers = { emptyList() },
                    clock = clock,
                    decodeDispatcher = testDispatcher(),
                )
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)

            layer.onCameraIdle(oldTown, zoom = 15.0, servers = servers)
            runCurrent()
            advanceTimeBy(60.seconds)
            runCurrent()
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
            assertEquals(listOf("old.example.org", "old.example.org"), hits)

            // User zooms out, goes to Settings, and switches to a working server while off-screen.
            layer.onCameraIdle(oldTown, zoom = 8.0, servers = servers)
            runCurrent()
            layer.setOnScreen(false)
            servers = listOf("https://fresh.example.org")
            layer.setServers(servers)
            runCurrent()
            assertEquals(listOf("old.example.org", "old.example.org"), hits)

            // Returning to the map probes the new server even at low zoom and clears the outage.
            layer.setOnScreen(true)
            runCurrent()
            assertEquals(listOf("old.example.org", "old.example.org", "fresh.example.org"), hits)
            assertEquals(emptySet(), health.missing.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun tryAgainWhileOffScreenAtZoom10AndZoom14SendsOneRequestAndClearsLoadingAndAsking() =
        runTest {
            val clock = schedulerClock()
            val fixture = FileSystem.SYSTEM.read("src/commonTest/fixtures/place/pinakes-bbox-zurich.json".toPath()) { readUtf8() }
            val zurichPage = parseMapPlaces(fixture)
            val asked = mutableListOf<GeoBox>()
            var pendingAnswer: kotlinx.coroutines.CompletableDeferred<SourceAnswer<MapPlacesPage>>? = null
            val data =
                object : PlaceData {
                    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = error("not used")

                    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("not used")

                    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("not used")

                    override suspend fun placesIn(
                        bbox: GeoBox,
                        cursor: String?,
                    ): SourceAnswer<MapPlacesPage> {
                        asked += bbox
                        return pendingAnswer?.await() ?: SourceAnswer.Unreachable
                    }

                    override suspend fun views(
                        uris: List<String>,
                        viewer: String?,
                    ): SourceAnswer<List<ResourceView>> = error("not used")

                    override suspend fun posts(
                        resourceId: String,
                        embeds: Boolean,
                        skip: Int,
                        limit: Int,
                    ): SourceAnswer<List<PlacePost>> = error("not used")

                    override suspend fun people(
                        ids: List<String>,
                        viewer: String?,
                    ): SourceAnswer<List<PlacePerson>> = error("not used")
                }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)
            val started = MutableStateFlow(true)
            backgroundScope.launch {
                retryUnavailablePinakes(
                    layer = layer,
                    online = MutableStateFlow(true),
                    started = started,
                    pinakesRetryAt = data::pinakesRetryAt,
                    clock = clock,
                )
            }

            // Zoom 10, active layer, off-screen, Pinakes marked missing: Try again probes once and settles.
            layer.onCameraIdle(oldTown, zoom = 10.0)
            runCurrent()
            started.value = false
            runCurrent()
            health.failed(ServicePart.Pinakes)

            pendingAnswer = kotlinx.coroutines.CompletableDeferred()
            health.tryAgain()
            runCurrent()
            assertEquals(1, asked.size, "off-screen Try again at zoom 10 must still probe Pinakes")
            assertEquals(setOf(ServicePart.Pinakes), health.retrying.value)

            pendingAnswer.complete(SourceAnswer.Unreachable)
            advanceUntilIdle()
            assertEquals(1, asked.size)
            assertFalse(layer.state.value.loading)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            // Retry again off-screen at zoom 10 and succeed: clears missing and asking.
            pendingAnswer = kotlinx.coroutines.CompletableDeferred()
            health.tryAgain()
            runCurrent()
            assertEquals(2, asked.size)
            pendingAnswer.complete(SourceAnswer.Answered(zurichPage, "p"))
            advanceUntilIdle()
            assertFalse(layer.state.value.loading)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(emptySet(), health.missing.value)

            // Zoom 14, active layer, off-screen, Pinakes marked missing: Try again sends one request and settles.
            pendingAnswer = null
            started.value = true
            runCurrent()
            layer.onCameraIdle(oldTown, zoom = 14.0)
            runCurrent()
            advanceTimeBy(2.seconds)
            runCurrent()
            assertEquals(4, asked.size)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            started.value = false
            runCurrent()
            pendingAnswer = kotlinx.coroutines.CompletableDeferred()
            health.tryAgain()
            runCurrent()
            assertEquals(5, asked.size, "off-screen Try again at zoom 14 must ask Pinakes immediately")
            assertTrue(layer.state.value.loading)
            assertEquals(setOf(ServicePart.Pinakes), health.retrying.value)

            pendingAnswer.complete(SourceAnswer.Unreachable)
            advanceUntilIdle()
            assertEquals(5, asked.size, "user Try again must not run a 2 s grace retry")
            assertFalse(layer.state.value.loading)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            // A follow-up off-screen Try again at zoom 14 that succeeds recovers places and clears loading/asking.
            pendingAnswer = kotlinx.coroutines.CompletableDeferred()
            health.tryAgain()
            runCurrent()
            assertEquals(6, asked.size)
            pendingAnswer.complete(SourceAnswer.Answered(zurichPage, "p"))
            advanceUntilIdle()
            assertFalse(layer.state.value.loading)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(emptySet(), health.missing.value)
            assertEquals(11, layer.state.value.places.size)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun earlyCancelledTryAgainClearsLoadingAndAsking() =
        runTest {
            val clock = schedulerClock()
            val gate = kotlinx.coroutines.CompletableDeferred<SourceAnswer<MapPlacesPage>>()
            val data =
                object : PlaceData {
                    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = error("not used")

                    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("not used")

                    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("not used")

                    override suspend fun placesIn(
                        bbox: GeoBox,
                        cursor: String?,
                    ): SourceAnswer<MapPlacesPage> = gate.await()

                    override suspend fun views(
                        uris: List<String>,
                        viewer: String?,
                    ): SourceAnswer<List<ResourceView>> = error("not used")

                    override suspend fun posts(
                        resourceId: String,
                        embeds: Boolean,
                        skip: Int,
                        limit: Int,
                    ): SourceAnswer<List<PlacePost>> = error("not used")

                    override suspend fun people(
                        ids: List<String>,
                        viewer: String?,
                    ): SourceAnswer<List<PlacePerson>> = error("not used")
                }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)
            layer.onCameraIdle(oldTown, zoom = 14.0)
            runCurrent()

            // External Pinakes outage while a request is not cooling down -> Try again starts loading and asking.
            health.failed(ServicePart.Pinakes)
            health.tryAgain()
            runCurrent()
            assertTrue(layer.state.value.loading)
            assertEquals(setOf(ServicePart.Pinakes), health.retrying.value)

            // Leaving the map mid-retry cancels the job early: neither loading nor asking stays on.
            layer.setOnScreen(false)
            runCurrent()
            assertFalse(layer.state.value.loading)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)

            // Hiding the layer mid-retry while an external reporter remains also clears loading and asking.
            layer.setOnScreen(true)
            runCurrent()
            health.tryAgain()
            runCurrent()
            assertTrue(layer.state.value.loading)
            assertEquals(setOf(ServicePart.Pinakes), health.retrying.value)
            layer.hide()
            runCurrent()
            assertFalse(layer.state.value.loading)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun cancellingRetryUnavailablePinakesSetsOffScreenAndStopsPendingGraceWait() =
        runTest {
            val clock = schedulerClock()
            val data = AreaData().apply { down = true }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)
            val retryJob =
                launch {
                    retryUnavailablePinakes(
                        layer = layer,
                        online = MutableStateFlow(true),
                        started = MutableStateFlow(true),
                        pinakesRetryAt = data::pinakesRetryAt,
                        clock = clock,
                    )
                }

            layer.onCameraIdle(oldTown, zoom = 14.0)
            runCurrent()
            assertEquals(1, data.asked.size)

            // Simulates the map leaving composition without started emitting false.
            retryJob.cancel()
            runCurrent()
            advanceTimeBy(120.seconds)
            runCurrent()
            assertEquals(1, data.asked.size, "cancelling retryUnavailablePinakes must stop pending 2 s grace wait")
            assertFalse(layer.state.value.loading)
            assertEquals(emptySet(), health.retrying.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun offScreenCameraIdleAtZoom14DuringZoom10ProbeDoesNotLeaveLoadingStuck() =
        runTest {
            val clock = schedulerClock()
            val gate = kotlinx.coroutines.CompletableDeferred<SourceAnswer<MapPlacesPage>>()
            var calls = 0
            val data =
                object : PlaceData {
                    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> = error("not used")

                    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = error("not used")

                    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("not used")

                    override suspend fun placesIn(
                        bbox: GeoBox,
                        cursor: String?,
                    ): SourceAnswer<MapPlacesPage> {
                        calls++
                        return gate.await()
                    }

                    override suspend fun views(
                        uris: List<String>,
                        viewer: String?,
                    ): SourceAnswer<List<ResourceView>> = error("not used")

                    override suspend fun posts(
                        resourceId: String,
                        embeds: Boolean,
                        skip: Int,
                        limit: Int,
                    ): SourceAnswer<List<PlacePost>> = error("not used")

                    override suspend fun people(
                        ids: List<String>,
                        viewer: String?,
                    ): SourceAnswer<List<PlacePerson>> = error("not used")
                }
            val health = ServiceHealth()
            val layer = MapPlacesLayer(data, this, clock, health = health)
            layer.onCameraIdle(oldTown, zoom = 10.0)
            runCurrent()
            layer.setOnScreen(false)
            health.failed(ServicePart.Pinakes)

            // User taps Try again off-screen at zoom 10 -> starts probe (askingArea = null).
            health.tryAgain()
            runCurrent()
            assertEquals(1, calls)
            assertFalse(layer.state.value.loading)
            assertEquals(setOf(ServicePart.Pinakes), health.retrying.value)

            // Off-screen onCameraIdle at zoom 14 arrives mid-probe: must not flip loading=true.
            layer.onCameraIdle(oldTown, zoom = 14.0)
            runCurrent()
            assertFalse(layer.state.value.loading, "in-flight zoom-10 probe must not set loading=true")

            gate.complete(SourceAnswer.Unreachable)
            advanceUntilIdle()
            assertFalse(layer.state.value.loading)
            assertEquals(emptySet(), health.retrying.value)
            assertEquals(setOf(ServicePart.Pinakes), health.missing.value)
        }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test
    fun returningOnlineOrToMapWithinMaxAgeRestoresCachedPinakesPlacesOverOfflineFallback() =
        runTest {
            val clock = schedulerClock()
            val data = AreaData()
            val offlineOnly = MapPlace("geo:47.37,8.54?q=Offline", "Offline", 47.37, 8.54, null, null)
            val kept = KeptArea(GeoBox(8.5, 47.3125, 8.5625, 47.4375), listOf(offlineOnly))
            val layer = MapPlacesLayer(data, this, clock, offline = kept, io = StandardTestDispatcher(testScheduler))

            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(1, data.asked.size)
            assertEquals(11, layer.state.value.places.size)
            assertNull(layer.state.value.fallback)

            // Switch offline -> offline fallback replaces map places; return online within maxAge -> cached places restored cleanly.
            layer.setOnline(false)
            advanceUntilIdle()
            assertEquals(
                listOf("geo:47.37,8.54?q=Offline"),
                layer.state.value.places
                    .map { it.uri },
            )
            assertEquals(MapPlacesFallback.OfflineAreas, layer.state.value.fallback)

            layer.setOnline(true)
            advanceUntilIdle()
            assertEquals(1, data.asked.size, "restoring fresh area cache must not re-query Pinakes")
            assertEquals(11, layer.state.value.places.size)
            assertNull(layer.state.value.fallback)

            // Same when toggled online off-screen and returning to the map.
            layer.setOnline(false)
            advanceUntilIdle()
            assertEquals(MapPlacesFallback.OfflineAreas, layer.state.value.fallback)
            layer.setOnScreen(false)
            layer.setOnline(true)
            advanceUntilIdle()
            layer.setOnScreen(true)
            advanceUntilIdle()
            assertEquals(1, data.asked.size)
            assertEquals(11, layer.state.value.places.size)
            assertNull(layer.state.value.fallback)
        }
}
