package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import okio.Path.Companion.toPath
import okio.fakefilesystem.FakeFileSystem
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class LastRouteTest {
    private val path = "/data/no_backup/last-route.json".toPath()

    private fun TestScope.store(
        fs: FakeFileSystem = FakeFileSystem(),
        job: Job = Job(),
    ): Pair<FakeFileSystem, DataStoreLastRouteStore> = fs to DataStoreLastRouteStore(fs, { path }, CoroutineScope(coroutineContext + job))

    private val kept =
        KeptRoute(
            place =
                PlaceRef(
                    uri = "https://www.openstreetmap.org/relation/3768127",
                    name = "Kunsthaus Zürich",
                    point = GeoPoint(47.3702, 8.5486),
                    osm = OsmId(OsmType.Relation, 3768127),
                    source = PlaceSource.Map,
                    address = "Heimplatz 1, 8001 Zürich",
                    category = "Museum",
                ),
            mode = TravelMode.Bike,
            reversed = true,
            from = RouteStart("osm:node/9", GeoPoint(47.3667, 8.5450), "Hotel Adler", OsmId(OsmType.Node, 9)),
            stops =
                listOf(
                    RouteStop("osm:node/21", GeoPoint(47.3748, 8.5435), "Central", OsmId(OsmType.Node, 21)),
                    RouteStop("geo:47.3722,8.5446", GeoPoint(47.3722, 8.5446), "Conditorei Schober"),
                ),
        )

    @Test
    fun roundTripsRouteWithStopsAndRestoresInNewStore() =
        runTest {
            val fs = FakeFileSystem()
            val job1 = Job()
            val (_, writer) = store(fs, job1)
            advanceUntilIdle()
            assertEquals(KeptRouteState.Read(null), writer.state.value)

            writer.save(kept)
            advanceUntilIdle()
            job1.cancel()

            val job2 = Job()
            val (_, reader) = store(fs, job2)
            assertEquals(KeptRouteState.Reading, reader.state.value)
            advanceUntilIdle()
            assertEquals(KeptRouteState.Read(kept), reader.state.value)

            // Clearing removes it on disk too.
            reader.save(null)
            advanceUntilIdle()
            job2.cancel()

            val job3 = Job()
            val (_, afterClear) = store(fs, job3)
            advanceUntilIdle()
            assertEquals(KeptRouteState.Read(null), afterClear.state.value)
            job3.cancel()
        }

    @Test
    fun transitDropsStopsAndCorruptOrOutOfRangeJsonYieldsNull() =
        runTest {
            val transitWithStops = kept.copy(mode = TravelMode.Transit)
            val decoded = decodeStoredRoute(encodeStoredRoute(storedRouteFileOf(transitWithStops))).toKeptRoute()
            assertEquals(emptyList(), decoded?.stops)
            assertEquals(TravelMode.Transit, decoded?.mode)

            val badCoords =
                """{"version":1,"route":{"place":{"uri":"u","lat":99.0,"lon":8.0},"mode":"Car"}}"""
            assertNull(decodeStoredRoute(badCoords).toKeptRoute())

            val fs = FakeFileSystem()
            fs.createDirectories(path.parent!!)
            fs.write(path) { writeUtf8("{not valid json") }
            val job = Job()
            val (_, reader) = store(fs, job)
            advanceUntilIdle()
            assertEquals(KeptRouteState.Read(null), reader.state.value)
            job.cancel()
        }

    @Test
    fun roundTripsThroughPointsInOrderAndDropsThemForTransit() {
        val through =
            listOf(
                RouteThroughPoint(GeoPoint(47.3755, 8.5441), legIndex = 0),
                RouteThroughPoint(GeoPoint(47.3712, 8.5469), legIndex = 2),
            )
        val withThrough = kept.copy(throughPoints = through)
        val decoded = decodeStoredRoute(encodeStoredRoute(storedRouteFileOf(withThrough))).toKeptRoute()
        assertEquals(withThrough, decoded)

        val transit = withThrough.copy(mode = TravelMode.Transit)
        val decodedTransit = decodeStoredRoute(encodeStoredRoute(storedRouteFileOf(transit))).toKeptRoute()
        assertEquals(emptyList(), decodedTransit?.throughPoints)

        // More than MAX_ROUTE_THROUGH_POINTS are capped cleanly on restore.
        val overCap = kept.copy(throughPoints = List(8) { i -> RouteThroughPoint(GeoPoint(47.37 + i * 0.001, 8.54), legIndex = 0) })
        val decodedCap = decodeStoredRoute(encodeStoredRoute(storedRouteFileOf(overCap))).toKeptRoute()
        assertEquals(MAX_ROUTE_THROUGH_POINTS, decodedCap?.throughPoints?.size)
    }
}
