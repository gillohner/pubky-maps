package to.pubky.maps.map

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.FileSystem
import okio.Path.Companion.toPath
import to.pubky.maps.TestClock
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.KeptPubkyPlaces
import to.pubky.maps.place.FollowedPlaceSocial
import to.pubky.maps.place.FollowedPlaceSource
import to.pubky.maps.place.GeoBox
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
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.minutes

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
            assertEquals(listOf(null, "1", null, "1", null), data.asked.map { it.second })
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
            assertEquals(2, data.asked.size)
            assertEquals(11, layer.state.value.places.size)
            // After a failure the next rest asks again.
            data.down = false
            layer.onCameraIdle(oldTown, zoom = 15.0)
            advanceUntilIdle()
            assertEquals(3, data.asked.size)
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
            assertEquals(data.asked.single().first, kept.asked.single())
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
            assertEquals(2, data.asked.size)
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
}
