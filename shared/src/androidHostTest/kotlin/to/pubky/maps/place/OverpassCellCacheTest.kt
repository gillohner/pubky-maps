package to.pubky.maps.place

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.db.OverpassCacheDatabase
import to.pubky.maps.search.SourceAnswer
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant

/**
 * Verifies [SqlOverpassCellStore] persistence across layer restarts, expiry, size capping and
 * malformed payload resilience against real SQLite.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class OverpassCellCacheTest {
    private val dir: File = Files.createTempDirectory("overpass-cache").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun openDriver(): JdbcSqliteDriver {
        val dbFile = File(dir, "overpass-cache.db")
        val existed = dbFile.exists()
        return JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties()).also { driver ->
            if (!existed) OverpassCacheDatabase.Schema.create(driver)
        }
    }

    @Test
    fun persistsCellsAcrossLayerRestartsExpiresOldEntriesAndEnforcesMaxCells() =
        runTest {
            val driver1 = openDriver()
            val store1 = SqlOverpassCellStore(driver1, maxCells = 3)
            val io = StandardTestDispatcher(testScheduler)
            var now = Instant.parse("2026-12-26T04:00:00Z")
            val clock =
                object : Clock {
                    override fun now(): Instant = now
                }
            val tokyo = gridCellOf(35.68, 139.65)
            val tokyoView = GeoBox(tokyo.box.west + 0.002, tokyo.box.south + 0.002, tokyo.box.east - 0.002, tokyo.box.north - 0.002)

            var networkCalls = 0
            val wheelchairPlace = WheelchairPlace(OsmId(OsmType.Node, 101), 35.681, 139.651, "Tokyo Café", Wheelchair.Yes)
            val toiletPlace = WheelchairPlace(OsmId(OsmType.Node, 102), 35.682, 139.652, null, Wheelchair.Limited, toilets = true)
            val layer1 =
                WheelchairLayer(
                    source = { servers, _ ->
                        networkCalls++
                        SourceAnswer.Answered(listOf(wheelchairPlace, toiletPlace), servers.first())
                    },
                    scope = backgroundScope,
                    clock = clock,
                    diskCache = store1.wheelchair(),
                    io = io,
                )
            layer1.onCameraIdle(tokyoView, zoom = 16.0, servers = listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(1, networkCalls)
            assertEquals(2, layer1.state.value.places.size)
            driver1.close()

            // Fresh process/layer instance 5 days later reads Tokyo from disk without hitting Overpass.
            now += 5.days
            val driver2 = openDriver()
            val store2 = SqlOverpassCellStore(driver2, maxCells = 3)
            var restartCalls = 0
            val layer2 =
                WheelchairLayer(
                    source = { servers, _ ->
                        restartCalls++
                        SourceAnswer.Answered(emptyList(), servers.first())
                    },
                    scope = backgroundScope,
                    clock = clock,
                    diskCache = store2.wheelchair(),
                    io = io,
                )
            layer2.onCameraIdle(tokyoView, zoom = 16.0, servers = listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(0, restartCalls)
            assertEquals(listOf(wheelchairPlace, toiletPlace), layer2.state.value.places)
            assertEquals(mapOf("wheelchair" to "yes"), layer2.detailsOf(wheelchairPlace.osm)?.facts)

            // Past 7-day TTL, disk entry is ignored and Overpass is asked again.
            now += 3.days
            layer2.onCameraIdle(tokyoView, zoom = 16.0, servers = listOf("https://overpass.example"), online = true)
            runCurrent()
            assertEquals(1, restartCalls)

            // Round-trip Vegan, TrailConditions and ForagingForests and test maxCells=3 cap.
            val veganCell = GridCell(10, 10)
            val trailCell = GridCell(11, 11)
            val forestCell = GridCell(12, 12)
            val veganPlace = VeganPlace(OsmId(OsmType.Way, 202), -23.55, -46.63, "SP Vegan", Vegan.Only)
            val trail =
                TrailWay(
                    OsmId(OsmType.Way, 303),
                    listOf(GeoPoint(47.35, 8.49), GeoPoint(47.351, 8.491)),
                    "Uetli",
                    SacScale.MountainHiking,
                    trailVisibility = "good",
                    surface = "gravel",
                )
            val forest = ForagingForest(OsmId(OsmType.Relation, 404), 47.35, 8.55, "Sihlwald", ForestType.Broadleaved)
            store2.vegan().write(veganCell, listOf(veganPlace), now + 1.days, now - 7.days)
            store2.trailConditions().write(trailCell, listOf(trail), now + 2.days, now - 7.days)
            store2.foragingForests().write(forestCell, listOf(forest), now + 3.days, now - 7.days)

            // Tokyo wheelchair row (older timestamp) was evicted when maxCells=3 kept the 3 newest cells.
            assertNull(store2.wheelchair().read(tokyo))
            assertEquals(listOf(veganPlace), assertNotNull(store2.vegan().read(veganCell)).places)
            assertEquals(listOf(trail), assertNotNull(store2.trailConditions().read(trailCell)).places)
            assertEquals(listOf(forest), assertNotNull(store2.foragingForests().read(forestCell)).places)

            // Corrupt payload or out-of-range coordinates in SQLite return null cleanly rather than throwing.
            val queries = OverpassCacheDatabase(driver2).overpassCacheQueries
            queries.upsertCell("vegan", 99, 99, now.toEpochMilliseconds(), "{bad")
            assertNull(store2.vegan().read(GridCell(99, 99)))
            queries.upsertCell(
                "trail_conditions",
                98,
                98,
                now.toEpochMilliseconds(),
                """[{"id":1,"points":[999.0,0.0,47.0,8.0],"sacScale":"MountainHiking"}]""",
            )
            assertNull(store2.trailConditions().read(GridCell(98, 98)))
            assertTrue(File(dir, "overpass-cache.db").isFile)
            driver2.close()
        }

    @Test
    fun corruptItemsAreSkippedWhileValidSiblingsSurviveAndAllCorruptCellReturnsNull() =
        runTest {
            val driver = openDriver()
            val store = SqlOverpassCellStore(driver)
            val now = Instant.parse("2026-12-26T04:00:00Z")
            val queries = OverpassCacheDatabase(driver).overpassCacheQueries

            queries.upsertCell(
                "trail_conditions",
                1,
                1,
                now.toEpochMilliseconds(),
                """[{"id":1,"points":[999.0,0.0,47.0,8.0],"sacScale":"MountainHiking"},{"id":2,"points":[47.35,8.49,47.351,8.491],"sacScale":"MountainHiking"}]""",
            )
            val trailCell = assertNotNull(store.trailConditions().read(GridCell(1, 1)))
            assertEquals(listOf(OsmId(OsmType.Way, 2)), trailCell.places.map { it.osm })

            queries.upsertCell(
                "wheelchair",
                2,
                2,
                now.toEpochMilliseconds(),
                """[{"type":"Node","id":0,"lat":47.0,"lon":8.0,"access":"Yes"},{"type":"Node","id":1,"lat":999.0,"lon":8.0,"access":"Yes"},{"type":"Node","id":3,"lat":47.37,"lon":8.54,"access":"Yes"}]""",
            )
            val wheelchairCell = assertNotNull(store.wheelchair().read(GridCell(2, 2)))
            assertEquals(listOf(OsmId(OsmType.Node, 3)), wheelchairCell.places.map { it.osm })

            queries.upsertCell(
                "wheelchair",
                3,
                3,
                now.toEpochMilliseconds(),
                """[{"type":"Node","id":1,"lat":999.0,"lon":8.0,"access":"Yes"}]""",
            )
            assertNull(store.wheelchair().read(GridCell(3, 3)))

            // Round-trips TransitOverpassCell with routes, ways, stops and CSS colours; drops bad entries cleanly.
            val transitCell = gridCellOf(35.6581, 139.7017)
            val cachedTransit =
                TransitOverpassCell(
                    cell = transitCell,
                    routes =
                        listOf(
                            TransitOverpassRoute(
                                relId = 101L,
                                mode = "train",
                                ref = "JY",
                                colourHex = "#ff0000",
                                name = "山手線",
                                wayIds = listOf(501L),
                                nodeIds = listOf(701L),
                            ),
                        ),
                    ways = mapOf(501L to listOf(GeoPoint(35.658, 139.701), GeoPoint(35.659, 139.702))),
                    stops = listOf(TransitOverpassStop(OsmId(OsmType.Node, 701L), "渋谷", GeoPoint(35.6581, 139.7015), "train", rank = 1)),
                )
            store.transit().write(transitCell, listOf(cachedTransit), now, now - 7.days)
            val readTransit = assertNotNull(store.transit().read(transitCell))
            assertEquals(listOf(cachedTransit), readTransit.places)

            queries.upsertCell("transit", 4, 4, now.toEpochMilliseconds(), """[{"x":99999,"y":0,"routes":[]}]""")
            assertNull(store.transit().read(GridCell(4, 4)))

            // Round-trips TransitOverpassRouteStops for 7 days and drops corrupt payloads.
            val routeStops =
                TransitOverpassRouteStops(
                    relId = 1972920L,
                    operatorName = "JR東日本",
                    stops = listOf(TransitOverpassStop(OsmId(OsmType.Node, 701L), "渋谷", GeoPoint(35.6581, 139.7015), "train", rank = 1)),
                )
            store.transitRoutes().write(1972920L, routeStops, now, now - 7.days)
            val readRoute = assertNotNull(store.transitRoutes().read(1972920L))
            assertEquals(routeStops, readRoute.value)

            queries.upsertCell("transit_route", 999L, 0L, now.toEpochMilliseconds(), """{"relId":-1}""")
            assertNull(store.transitRoutes().read(999L))
            driver.close()
        }
}
