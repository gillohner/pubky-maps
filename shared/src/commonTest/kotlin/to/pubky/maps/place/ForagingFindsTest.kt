package to.pubky.maps.place

import androidx.compose.runtime.saveable.SaverScope
import io.ktor.client.HttpClient
import io.ktor.client.engine.mock.MockEngine
import io.ktor.client.engine.mock.respond
import io.ktor.client.engine.mock.respondError
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.http.headersOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.map.ForagingFindAreaSaver
import to.pubky.maps.map.foragingFindBadgeFeatures
import to.pubky.maps.map.foragingFindCellFeatures
import to.pubky.maps.map.foragingFindOfPin
import to.pubky.maps.map.foragingPickerTarget
import to.pubky.maps.schedulerClock
import to.pubky.maps.search.PinakesLimits
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPostView
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.minutes

/**
 * S2 Pubky foraging finds: 0.01° (~1 km) grid snapping, Pinakes `/v1/search` queries, 12-month
 * typed-find expiry, layer lifecycle and GeoJSON/Saver helpers.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ForagingFindsTest {
    @Test
    fun cellsSnapExactCoordinatesToTwoDecimalsAndBuildPublicGridLink() {
        val zurich = foragingFindCellOf(47.376887, 8.541694)
        assertEquals(ForagingFindCell(4738, 854), zurich)
        assertEquals("geo:47.38,8.54", zurich.geoUri)
        assertEquals(ForagingCell(473, 85), zurich.parentCell)
        val ref = zurich.toPlaceRef()
        assertEquals("geo:47.38,8.54", ref.uri)
        assertEquals("Foraging area · 47.38° N, 8.54° E", ref.name)
        assertEquals(PlaceSource.Map, ref.source)
        assertEquals(47.38, ref.point!!.lat, 1e-6)
        assertEquals(8.54, ref.point.lon, 1e-6)

        // Halves round away from zero and trailing zeros strip, matching Rust geo_place_uri.
        assertEquals("geo:-8.55,47.01", foragingFindCellOf(-8.545, 47.005).geoUri)
        assertEquals("geo:0,-0.01", foragingFindCellOf(-0.0049, -0.0051).geoUri)
        assertEquals("geo:47.4,8.54", foragingFindCellOf(47.40, 8.54).geoUri)
        assertEquals("geo:47.38,8.5", foragingFindCellOf(47.38, 8.50).geoUri)
        assertEquals("geo:47.4,8.5", foragingFindCellOf(47.40, 8.50).geoUri)
        assertEquals("geo:47.4,8.5", foragingFindCellOf(47.40, 8.50).toPlaceRef().uri)
        assertEquals("geo:47,8", foragingFindCellOf(47.00, 8.00).geoUri)
        assertEquals("geo:0,0", foragingFindCellOf(0.0, 0.0).geoUri)
        assertEquals("geo:-0.1,-1", foragingFindCellOf(-0.10, -1.00).geoUri)

        // Integer floorDiv keeps tenth-of-degree boundaries in their own 0.1° cell.
        assertEquals(ForagingCell(474, 86), ForagingFindCell(4740, 860).parentCell)
        assertEquals(ForagingCell(-1, -1), ForagingFindCell(-1, -10).parentCell)
    }

    @Test
    fun aggregationSnapsExactPlacesDeduplicatesAndDropsTypedFindsOlderThanTwelveMonths() {
        val nowMs = 1_800_000_000_000L
        val recentMs = nowMs - 10L * 86_400_000L
        val expiredMs = nowMs - MAX_TYPED_FIND_AGE_MS - 1_000L
        val places =
            listOf(
                // Exact OSM node inside cell (4738, 854): must snap to 47.38, 8.54, never expose 47.376887.
                MapPlace(
                    uri = "https://www.openstreetmap.org/node/101",
                    name = "Secret Spot",
                    lat = 47.376887,
                    lon = 8.541694,
                    type = null,
                    category = null,
                ),
                // Coarse geo card in the same cell.
                MapPlace(
                    uri = "geo:47.38,8.54",
                    name = null,
                    lat = 47.38,
                    lon = 8.54,
                    type = null,
                    category = null,
                ),
                // Duplicate URI should not double-count.
                MapPlace(
                    uri = "geo:47.38,8.54",
                    name = null,
                    lat = 47.38,
                    lon = 8.54,
                    type = null,
                    category = null,
                ),
                // Another cell.
                MapPlace(
                    uri = "https://www.openstreetmap.org/way/202",
                    name = "Sihlwald",
                    lat = 47.274,
                    lon = 8.556,
                    type = null,
                    category = null,
                ),
            )
        val typedFinds =
            listOf(
                TypedPostView(
                    uri = "pubky://a/pub/maps/v1/posts/1",
                    author = "a",
                    createdAt = recentMs,
                    parent = "geo:47.38,8.54",
                    point = GeoPoint(47.38, 8.54),
                    content = TypedContent.Found("Cantharellus cibarius", "Chanterelle", 12),
                ),
                TypedPostView(
                    uri = "pubky://b/pub/maps/v1/posts/2",
                    author = "b",
                    createdAt = expiredMs,
                    parent = "geo:47.41,8.51",
                    point = GeoPoint(47.41, 8.51),
                    content = TypedContent.Found("Boletus edulis", "Porcini", 3),
                ),
                // Forest area find resolved through stored place points.
                TypedPostView(
                    uri = "pubky://c/pub/maps/v1/posts/3",
                    author = "c",
                    createdAt = recentMs,
                    parent = "https://www.openstreetmap.org/way/202",
                    point = null,
                    content = TypedContent.Found("Morchella esculenta", null, 5),
                ),
                // Coarse geo URI with null point falls back to geoLinkPoint(parent).
                TypedPostView(
                    uri = "pubky://d/pub/maps/v1/posts/4",
                    author = "d",
                    createdAt = recentMs,
                    parent = "geo:47.38,8.54",
                    point = null,
                    content = TypedContent.Found("Boletus edulis", "Porcini", 2),
                ),
            )
        val areas =
            aggregateForagingFinds(
                places = places,
                typedFinds = typedFinds,
                typedPoints = mapOf("https://www.openstreetmap.org/way/202" to GeoPoint(47.274, 8.556)),
                nowMs = nowMs,
            )
        assertEquals(2, areas.size)
        val cell1 = areas.first { it.cell == ForagingFindCell(4738, 854) }
        assertEquals(4, cell1.count)
        assertEquals(listOf("Chanterelle", "Porcini"), cell1.speciesHints)

        val cell2 = areas.first { it.cell == ForagingFindCell(4727, 856) }
        assertEquals(2, cell2.count)
        assertEquals(listOf("Morchella esculenta"), cell2.speciesHints)
    }

    @Test
    fun oneGeoLinkWithThreeTaggersCountsThreeFinds() {
        val place =
            MapPlace(
                uri = "geo:47.36,8.55",
                name = null,
                lat = 47.36,
                lon = 8.55,
                type = null,
                category = null,
            )
        val view =
            ResourceView(
                id = "res-1",
                uri = "geo:47.36,8.55",
                tags =
                    listOf(
                        ViewTag("foraging", listOf("pk1", "pk2"), count = 2, tagUri = null),
                        ViewTag("chanterelle", listOf("pk2", "pk3"), count = 2, tagUri = null),
                        ViewTag("unrelated", listOf("pk4", "pk5"), count = 2, tagUri = null),
                    ),
                replies = 0,
                embeds = 0,
            )
        val areas = aggregateForagingFinds(places = listOf(place), viewsByUri = mapOf(place.uri to view))
        assertEquals(1, areas.size)
        assertEquals(ForagingFindCell(4736, 855), areas.single().cell)
        assertEquals(3, areas.single().count)
    }

    @Test
    fun httpSourceBuildsForagingTagsUrlAndFallsOverOnError() =
        runTest {
            val requestedUrls = mutableListOf<String>()
            val client =
                HttpClient(MockEngine) {
                    engine {
                        addHandler { request ->
                            val url = request.url.toString()
                            requestedUrls += url
                            if (url.startsWith("https://down.example")) {
                                respondError(HttpStatusCode.ServiceUnavailable)
                            } else {
                                respond(
                                    content =
                                        """
                                        {
                                          "items": [
                                            {
                                              "uri": "geo:47.36,8.55",
                                              "name": null,
                                              "point": { "lat": 47.36, "lon": 8.55 },
                                              "type": "Place",
                                              "type_path": ["Thing", "Place"]
                                            }
                                          ],
                                          "cursor": null
                                        }
                                        """.trimIndent(),
                                    headers = headersOf(HttpHeaders.ContentType, "application/json"),
                                )
                            }
                        }
                    }
                }
            val source =
                HttpForagingFindSource(
                    client = client,
                    pinakesServers = { listOf("https://down.example", "https://up.example") },
                    pinakesLimits = { server -> if (server == "https://up.example") PinakesLimits(searchPage = 100) else null },
                )
            val answer = source.findsIn(GeoBox(8.5, 47.3, 8.6, 47.4), cursor = null)
            assertIs<SourceAnswer.Answered<MapPlacesPage>>(answer)
            assertEquals(1, answer.value.places.size)
            assertEquals(2, requestedUrls.size)
            val upUrl = requestedUrls[1]
            assertTrue("tags=foraging%2Cmushroom%2Cchanterelle%2Cporcini%2Cmorel" in upUrl, upUrl)
            assertTrue("referenced=true" in upUrl, upUrl)
            assertTrue("sort=activity" in upUrl, upUrl)
            assertTrue("limit=100" in upUrl, upUrl)
            assertFalse("match=" in upUrl, upUrl)
        }

    @Test
    fun layerRespectsZoomOfflineCacheAndRetry() =
        runTest(StandardTestDispatcher()) {
            var asks = 0
            var failNext = false
            val source =
                ForagingFindSource { _, _ ->
                    asks++
                    if (failNext) {
                        SourceAnswer.Unreachable
                    } else {
                        SourceAnswer.Answered(
                            MapPlacesPage(
                                listOf(
                                    MapPlace(
                                        uri = "https://www.openstreetmap.org/node/5",
                                        name = "Exact Spot",
                                        lat = 47.356,
                                        lon = 8.553,
                                        type = null,
                                        category = null,
                                    ),
                                ),
                                cursor = null,
                            ),
                            "https://pinakes.example",
                        )
                    }
                }
            val layer = ForagingFindLayer(source, backgroundScope, schedulerClock())
            val view = GeoBox(8.52, 47.33, 8.58, 47.38)

            // Below zoom 12: asks nothing and stays zoomed out.
            layer.onCameraIdle(view, zoom = 11.5, online = true, servers = listOf("https://pinakes.example"))
            runCurrent()
            assertEquals(0, asks)
            assertTrue(layer.state.value.zoomedOut)

            // Offline at zoom 13: asks nothing.
            layer.onCameraIdle(view, zoom = 13.0, online = false, servers = listOf("https://pinakes.example"))
            runCurrent()
            assertEquals(0, asks)
            assertFalse(layer.state.value.zoomedOut)
            assertFalse(layer.state.value.unreachable)

            // Online at zoom 13: asks once and snaps to 0.01° cell (4736, 855).
            layer.onCameraIdle(view, zoom = 13.0, online = true, servers = listOf("https://pinakes.example"))
            runCurrent()
            assertEquals(1, asks)
            assertEquals(
                listOf(ForagingFindCell(4736, 855)),
                layer.state.value.cells
                    .map { it.cell },
            )
            assertEquals(1, layer.findsInCell(ForagingCell(473, 85)).size)

            // Inside cached area before 5 minutes: no extra request.
            layer.onCameraIdle(view, zoom = 13.5, online = true, servers = listOf("https://pinakes.example"))
            runCurrent()
            assertEquals(1, asks)

            // When onCameraIdle is called with online = false while open, cached cells stay in memory with no extra request.
            layer.onCameraIdle(view, zoom = 13.0, online = false, servers = listOf("https://pinakes.example"))
            runCurrent()
            assertEquals(1, asks)
            assertEquals(
                listOf(ForagingFindCell(4736, 855)),
                layer.state.value.cells
                    .map { it.cell },
            )
            assertFalse(layer.state.value.unreachable)

            // Past 5 minutes and server fails: marks unreachable, tryAgain recovers.
            advanceTimeBy(6.minutes)
            failNext = true
            layer.onCameraIdle(view, zoom = 13.5, online = true, servers = listOf("https://pinakes.example"))
            runCurrent()
            assertEquals(2, asks)
            assertTrue(layer.state.value.unreachable)

            failNext = false
            assertTrue(layer.tryAgain())
            runCurrent()
            assertEquals(3, asks)
            assertFalse(layer.state.value.unreachable)

            layer.hide()
            assertTrue(layer.state.value.zoomedOut)
        }

    @Test
    fun cancellingInFlightFetchDoesNotPoisonCacheAndTypedUpdateMerges() =
        runTest(StandardTestDispatcher()) {
            var asks = 0
            val firstFetch = CompletableDeferred<SourceAnswer<MapPlacesPage>>()
            val source =
                ForagingFindSource { _, _ ->
                    asks++
                    if (asks == 1) {
                        firstFetch.await()
                    } else {
                        SourceAnswer.Answered(MapPlacesPage(emptyList(), cursor = null), "https://pinakes.example")
                    }
                }
            val clock = schedulerClock()
            val layer = ForagingFindLayer(source, backgroundScope, clock)
            val view = GeoBox(8.52, 47.33, 8.58, 47.38)

            // Start a fetch, then hide before it completes: next camera idle must ask again.
            layer.onCameraIdle(view, zoom = 13.0, online = true, servers = listOf("https://pinakes.example"))
            runCurrent()
            assertEquals(1, asks)
            layer.hide()

            layer.onCameraIdle(view, zoom = 13.0, online = true, servers = listOf("https://pinakes.example"))
            runCurrent()
            assertEquals(2, asks)
            assertTrue(
                layer.state.value.cells
                    .isEmpty(),
            )

            // Typed finds pushed via updateTypedFinds show immediately while layer stays open.
            layer.updateTypedFinds(
                typedFinds =
                    listOf(
                        TypedPostView(
                            uri = "pubky://a/pub/maps/v1/posts/9",
                            author = "a",
                            createdAt = clock.now().toEpochMilliseconds(),
                            parent = "geo:47.36,8.55",
                            point = null,
                            content = TypedContent.Found("Cantharellus cibarius", "Chanterelle", 3),
                        ),
                    ),
                typedPoints = emptyMap(),
                normalize = { it },
            )
            assertEquals(1, layer.state.value.cells.size)
            assertEquals(
                ForagingFindCell(4736, 855),
                layer.state.value.cells
                    .single()
                    .cell,
            )
        }

    @Test
    fun geoJsonFeaturesAndSaverRoundTripGridCell() {
        val area = ForagingFindArea(ForagingFindCell(4738, 854), count = 4, speciesHints = listOf("Chanterelle", "Porcini"))
        val boxes = foragingFindCellFeatures(listOf(area))
        val badges = foragingFindBadgeFeatures(listOf(area))
        assertEquals(1, boxes.features.size)
        assertEquals(1, badges.features.size)
        assertEquals(area, foragingFindOfPin(listOf(badges.features.single().properties), listOf(area)))

        val scope = SaverScope { true }
        val saved = with(ForagingFindAreaSaver) { scope.save(area) } as List<*>
        assertEquals(area, ForagingFindAreaSaver.restore(saved))

        assertNull(ForagingFindAreaSaver.restore(saved.take(2)))
        assertNull(ForagingFindAreaSaver.restore(saved.toMutableList().also { it[0] = 9999 }))
        assertNull(ForagingFindAreaSaver.restore(saved.toMutableList().also { it[1] = -18001 }))
        assertNull(ForagingFindAreaSaver.restore(saved.toMutableList().also { it[2] = -1 }))
        assertNull(ForagingFindAreaSaver.restore(saved.toMutableList().also { it[3] = -1 }))
        assertNull(ForagingFindAreaSaver.restore(saved.toMutableList().also { it[3] = 50 }))
        assertNull(ForagingFindAreaSaver.restore(saved.toMutableList().also { it[4] = 123 }))

        val center = Position(longitude = 8.54, latitude = 47.37)
        val cell = ForagingCell(473, 85)
        assertNull(foragingPickerTarget(Position(longitude = Double.NaN, latitude = 47.37), cell, center, currentZoom = 14.0))
        assertEquals(
            center to 13.0,
            foragingPickerTarget(Position(longitude = 190.0, latitude = 95.0), cell, center, currentZoom = 10.0),
        )
    }

    @Test
    fun placesEmitBeforeSlowNexusViewsCompleteThenUpdateTaggerCounts() =
        runTest(StandardTestDispatcher()) {
            val view = GeoBox(8.52, 47.33, 8.58, 47.38)
            val place =
                MapPlace(
                    uri = "geo:47.36,8.55",
                    name = null,
                    lat = 47.36,
                    lon = 8.55,
                    type = null,
                    category = null,
                )
            val viewsDeferred = CompletableDeferred<SourceAnswer<List<ResourceView>>>()
            val layer =
                ForagingFindLayer(
                    source = { _, _ -> SourceAnswer.Answered(MapPlacesPage(listOf(place), cursor = null), "https://pinakes.example") },
                    scope = backgroundScope,
                    clock = schedulerClock(),
                    viewsSource = { viewsDeferred.await() },
                )

            layer.onCameraIdle(view, zoom = 13.0, online = true, servers = listOf("https://pinakes.example"))
            runCurrent()

            // Places show immediately with count 1 while Nexus by_ids is still in flight.
            assertEquals(1, layer.state.value.cells.size)
            assertEquals(
                1,
                layer.state.value.cells
                    .single()
                    .count,
            )

            viewsDeferred.complete(
                SourceAnswer.Answered(
                    listOf(
                        ResourceView(
                            id = "res-1",
                            uri = "geo:47.36,8.55",
                            tags = listOf(ViewTag("foraging", listOf("pk1", "pk2", "pk3"), count = 3, tagUri = null)),
                            replies = 0,
                            embeds = 0,
                        ),
                    ),
                    "https://nexus.example",
                ),
            )
            runCurrent()

            assertEquals(
                3,
                layer.state.value.cells
                    .single()
                    .count,
            )
        }

    @Test
    fun pickerTargetZoomsToAtLeastThirteenWithOrWithoutUserInCell() {
        val cell = ForagingCell(473, 85)
        val cameraCenter = Position(longitude = 8.54, latitude = 47.37)
        val insideUser = Position(longitude = 8.55, latitude = 47.35)
        val outsideUser = Position(longitude = 8.70, latitude = 47.50)

        // User inside cell from zoom 10: moves to user at zoom 13.
        assertEquals(insideUser to 13.0, foragingPickerTarget(insideUser, cell, cameraCenter, 10.0))
        // No user or user outside cell from zoom 10: keeps view centre and zooms to 13.
        assertEquals(cameraCenter to 13.0, foragingPickerTarget(null, cell, cameraCenter, 10.0))
        assertEquals(cameraCenter to 13.0, foragingPickerTarget(outsideUser, cell, cameraCenter, 10.0))
        // Already at zoom >= 13 without user in cell: keeps camera as is.
        assertEquals(null, foragingPickerTarget(outsideUser, cell, cameraCenter, 14.0))
        // User inside cell already at zoom 15: keeps zoom 15.
        assertEquals(insideUser to 15.0, foragingPickerTarget(insideUser, cell, cameraCenter, 15.0))
    }

    @Test
    fun pickerTargetDoesNotZoomWhenAFlightRestedAHairUnderThirteen() {
        val cell = ForagingCell(473, 85)
        val cameraCenter = Position(longitude = 8.54, latitude = 47.37)
        val insideUser = Position(longitude = 8.55, latitude = 47.35)
        val outsideUser = Position(longitude = 8.70, latitude = 47.50)
        val zoom = 13.0 - 2e-9

        assertEquals(null, foragingPickerTarget(outsideUser, cell, cameraCenter, zoom))
        assertEquals(insideUser to zoom, foragingPickerTarget(insideUser, cell, cameraCenter, zoom))
    }
}
