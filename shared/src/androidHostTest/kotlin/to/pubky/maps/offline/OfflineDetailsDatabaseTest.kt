package to.pubky.maps.offline

import app.cash.sqldelight.db.QueryResult
import app.cash.sqldelight.db.SqlCursor
import app.cash.sqldelight.db.SqlDriver
import app.cash.sqldelight.db.SqlPreparedStatement
import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.db.OfflinePlacesDatabase
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.MotorhomeKind
import to.pubky.maps.place.Vegan
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.search.SearchArea
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

/** The OSM details of the offline areas on this machine's SQLite (the app uses Android's), in the offline places' file. */
class OfflineDetailsDatabaseTest {
    private val dir: File = Files.createTempDirectory("offline-details").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun driver(name: String = "offline-places.db") = JdbcSqliteDriver("jdbc:sqlite:${File(dir, name).path}", Properties())

    private fun node(id: Long) = OsmId(OsmType.Node, id)

    @Test
    fun keepsEachAreasDetailsAndGivesAnElementThoseOfTheAreaFetchedLast() {
        val driver = driver()
        OfflinePlacesDatabase.Schema.create(driver)
        val store = SqlOfflineDetails(driver)
        assertEquals(emptyMap(), store.areas())
        assertNull(store.detailsOf(node(1)))

        store.replace(
            "zh",
            100,
            listOf(ElementDetails(node(1), mapOf("opening_hours" to "Mo-Fr 08:00-18:00", "phone" to "+41 44 000 00 00"))),
        )
        store.replace("west", 200, listOf(ElementDetails(node(1), mapOf("opening_hours" to "24/7"))))
        store.replace("zh", 50, listOf(ElementDetails(OsmId(OsmType.Way, 1), mapOf("website" to "https://example.ch"))))

        assertEquals(mapOf("zh" to 50L, "west" to 200L), store.areas())
        assertEquals(KeptDetails(mapOf("opening_hours" to "24/7"), 200, askedPlugs = true), store.detailsOf(node(1)))
        assertEquals(KeptDetails(mapOf("website" to "https://example.ch"), 50, askedPlugs = true), store.detailsOf(OsmId(OsmType.Way, 1)))
        store.delete("west")
        assertNull(store.detailsOf(node(1)), "the area that had it replaced its details, the other was deleted")
        assertEquals(mapOf("zh" to 50L), store.areas())
    }

    @Test
    fun detailsWrittenInAShapeThisVersionCannotReadAreAsIfNotKept() {
        val driver = driver()
        OfflinePlacesDatabase.Schema.create(driver)
        driver.execute(null, "INSERT INTO details_area(id, fetched_at) VALUES ('zh', 1)", 0)
        driver.execute(null, "INSERT INTO details VALUES ('zh', 'Node', 1, '[\"not a map\"]')", 0)
        assertNull(SqlOfflineDetails(driver).detailsOf(node(1)))
    }

    @Test
    fun theDetailsLiveBesideThePlacesAndDoNotGoWhenAnAreasPlacesAreReadAgain() {
        val driver = driver()
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        val details = SqlOfflineDetails(driver)
        details.replace("zh", 1, listOf(ElementDetails(node(1), mapOf("phone" to "+41"))))
        index.replace("zh", 2, sequenceOf(OfflinePlace("Café", node(1), "amenity", "cafe", "Café", GeoPoint(47.37, 8.54))))
        index.delete("zh")
        assertEquals(mapOf("phone" to "+41"), details.detailsOf(node(1))?.facts)
    }

    @Test
    fun aVersionThreeDatabaseKeepsItsPlacesAndGetsTheDetailsTables() {
        val driver = driver("v3.db")
        // The schema of version 3.
        listOf(
            "CREATE TABLE area (id TEXT NOT NULL PRIMARY KEY, new_data_at INTEGER NOT NULL)",
            "CREATE TABLE place (id INTEGER PRIMARY KEY AUTOINCREMENT, area TEXT NOT NULL, name TEXT NOT NULL, osm_type TEXT, " +
                "osm_id INTEGER, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, category TEXT, lat REAL NOT NULL, lon REAL NOT NULL, " +
                "locality TEXT)",
            "CREATE INDEX place_area ON place(area)",
            "CREATE INDEX place_osm ON place(osm_id, osm_type) WHERE osm_id IS NOT NULL",
            "CREATE INDEX place_point ON place(lat, lon)",
            "CREATE INDEX place_label ON place(lat, lon) WHERE tag_key = 'place'",
            "CREATE TABLE word (word TEXT NOT NULL, place INTEGER NOT NULL)",
            "CREATE INDEX word_word ON word(word)",
            "CREATE INDEX word_place ON word(place)",
            "INSERT INTO area VALUES ('a', 5)",
            "INSERT INTO place VALUES (1, 'a', 'Café Rosa', 'Node', 1, 'amenity', 'cafe', 'Café', 47.3700, 8.5410, 'Zürich')",
        ).forEach { driver.execute(null, it, 0) }

        OfflinePlacesDatabase.Schema.migrate(driver, 3, OfflinePlacesDatabase.Schema.version)

        val fresh = driver("fresh.db").also { OfflinePlacesDatabase.Schema.create(it) }
        assertEquals(layout(fresh), layout(driver), "the migrated file has the tables and indexes of a new one")
        assertEquals(mapOf("a" to 5L), SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined).areas())
        val details = SqlOfflineDetails(driver)
        assertEquals(emptyMap(), details.areas(), "no details yet: every area is fetched")
        details.replace("a", 7, listOf(ElementDetails(node(1), mapOf("wheelchair" to "yes"))))
        assertEquals(KeptDetails(mapOf("wheelchair" to "yes"), 7, askedPlugs = true), details.detailsOf(node(1)))
    }

    /** Each table's columns (name, type, not null, primary key) and each index's table and columns, by name. */
    private fun layout(driver: JdbcSqliteDriver): Map<String, List<String>> {
        fun rows(
            sql: String,
            columns: Int,
        ): List<List<String?>> =
            driver
                .executeQuery(null, sql, { c ->
                    QueryResult.Value(buildList { while (c.next().value) add((0 until columns).map { c.getString(it) }) })
                }, 0)
                .value
        return rows("SELECT type, name, tbl_name FROM sqlite_master WHERE name NOT LIKE 'sqlite_%'", 3).associate { (type, name, table) ->
            val info =
                if (type == "table") {
                    rows("SELECT name, type, \"notnull\", pk FROM pragma_table_info('$name')", 4)
                } else {
                    rows("SELECT name FROM pragma_index_info('$name')", 1)
                }
            "$type $name" to listOf(table!!) + info.map { it.joinToString(" ") } +
                listOfNotNull(
                    rows(
                        "SELECT sql FROM sqlite_master WHERE name = '$name'",
                        1,
                    ).single().single()?.substringAfter(" WHERE ", "")?.ifEmpty { null },
                )
        }
    }

    @Test
    fun theLargestAreaOneDownloadMayTakeIsKeptInSecondsAndReadInAMillisecond() {
        // 84,000 elements: Zürich and its surroundings, about the largest area one download may take.
        val details =
            (1L..84_000L).map {
                ElementDetails(
                    node(it),
                    mapOf("opening_hours" to "Mo-Fr 08:00-18:00", "website" to "https://example.ch/$it"),
                )
            }
        driver().use { driver ->
            OfflinePlacesDatabase.Schema.create(driver)
            val store = SqlOfflineDetails(driver)
            val write = measureTime { store.replace("zh", 1, details) }
            assertTrue(write.inWholeSeconds < 10, "writing took $write")
        }
        // Compare in turns against a copy without details_osm (fastestOfEach): on a busy CI runner
        // parallel compilation can push 100 JDBC reads past a tight wall-clock cap, while the ratio
        // still catches a missing or unused index at any machine speed.
        File(dir, "offline-places.db").copyTo(File(dir, "unindexed.db"))
        val (withoutIndex, withIndex) =
            driver().use { indexedDriver ->
                driver("unindexed.db").use { unindexedDriver ->
                    unindexedDriver.execute(null, "DROP INDEX IF EXISTS details_osm", 0)
                    val indexed = SqlOfflineDetails(indexedDriver)
                    val unindexed = SqlOfflineDetails(unindexedDriver)
                    fastestOfEach(
                        { repeat(20) { assertNotNull(unindexed.detailsOf(node(42_000L + it))) } },
                        { repeat(20) { assertNotNull(indexed.detailsOf(node(42_000L + it))) } },
                    )
                }
            }
        println("20 detail reads with index in $withIndex, without details_osm in $withoutIndex")
        assertTrue(withIndex < 100.milliseconds, "20 reads took $withIndex at best")
        assertTrue(
            withIndex * 3 < withoutIndex,
            "20 indexed reads took $withIndex, without details_osm $withoutIndex",
        )
    }

    @Test
    fun wheelchairInBoxReadsKeptDetailsNewestFirstAndSkipsStreets() {
        val driver = driver()
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        val store = SqlOfflineDetails(driver)
        index.replace(
            "a1",
            1,
            sequenceOf(
                OfflinePlace("Café", node(1), "amenity", "cafe", "Café", GeoPoint(47.370, 8.540)),
                OfflinePlace("Bistro", OsmId(OsmType.Way, 2), "amenity", "restaurant", "Restaurant", GeoPoint(47.371, 8.541)),
                OfflinePlace("Bahnhofstrasse", OsmId(OsmType.Way, 3), "highway", "residential", "Street", GeoPoint(47.372, 8.542)),
                OfflinePlace("WC", node(4), "amenity", "toilets", "Toilets", GeoPoint(47.373, 8.543)),
                OfflinePlace("Stop", node(6), "highway", "bus_stop", "Stop", GeoPoint(47.360, 8.530)),
                OfflinePlace("Lift", node(7), "highway", "elevator", "Elevator", GeoPoint(47.374, 8.544)),
                OfflinePlace("Platform", OsmId(OsmType.Way, 8), "railway", "platform", null, GeoPoint(47.374, 8.544)),
                OfflinePlace("StopPos", node(9), "public_transport", "stop_position", null, GeoPoint(47.374, 8.544)),
                OfflinePlace("North", node(10), "amenity", "cafe", "Café", GeoPoint(47.380, 8.540)),
                OfflinePlace("East", node(11), "amenity", "cafe", "Café", GeoPoint(47.370, 8.550)),
                OfflinePlace("Far", node(5), "amenity", "cafe", "Café", GeoPoint(47.500, 8.540)),
            ),
        )
        store.replace(
            "a1",
            100,
            listOf(
                ElementDetails(node(1), mapOf("wheelchair" to "yes")),
                ElementDetails(OsmId(OsmType.Way, 2), mapOf("wheelchair" to "yes")),
                ElementDetails(OsmId(OsmType.Way, 3), mapOf("wheelchair" to "no")),
                ElementDetails(node(4), mapOf("wheelchair" to "designated")),
                ElementDetails(node(6), mapOf("wheelchair" to "yes")),
                ElementDetails(node(7), mapOf("wheelchair" to "yes")),
                ElementDetails(OsmId(OsmType.Way, 8), mapOf("wheelchair" to "yes")),
                ElementDetails(node(9), mapOf("wheelchair" to "yes")),
                ElementDetails(node(10), mapOf("wheelchair" to "yes")),
                ElementDetails(node(11), mapOf("wheelchair" to "yes")),
                ElementDetails(node(5), mapOf("wheelchair" to "yes")),
            ),
        )
        // Newer area updates node(1) to limited and drops wheelchair from way(2).
        store.replace(
            "a2",
            200,
            listOf(
                ElementDetails(node(1), mapOf("wheelchair" to "limited")),
                ElementDetails(OsmId(OsmType.Way, 2), mapOf("phone" to "+41 44 000 00 00")),
            ),
        )
        val box = GeoBox(west = 8.53, south = 47.36, east = 8.55, north = 47.38)
        val found = store.wheelchairIn(box).associateBy { it.osm }
        assertEquals(setOf(node(1), node(4), node(6), node(7)), found.keys)
        assertEquals(Wheelchair.Limited, found[node(1)]?.access)
        assertEquals(Wheelchair.Yes, found[node(4)]?.access)
        assertEquals(true, found[node(4)]?.toilets)
        assertEquals(Wheelchair.Yes, found[node(6)]?.access)
        assertEquals(Wheelchair.Yes, found[node(7)]?.access)
    }

    @Test
    fun bitcoinInBoxReadsKeptDetailsNewestFirstAndSkipsRoutes() {
        val driver = driver()
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        val store = SqlOfflineDetails(driver)
        index.replace(
            "a1",
            1,
            sequenceOf(
                OfflinePlace("Café", node(1), "amenity", "cafe", "Café", GeoPoint(47.370, 8.540)),
                OfflinePlace("Shop", OsmId(OsmType.Way, 2), "shop", "bakery", "Bakery", GeoPoint(47.371, 8.541)),
                OfflinePlace("Hotel", OsmId(OsmType.Relation, 3), "tourism", "hotel", "Hotel", GeoPoint(47.372, 8.542)),
                OfflinePlace("Route", OsmId(OsmType.Relation, 4), "route", "bus", null, GeoPoint(47.373, 8.543)),
                OfflinePlace("Far", node(5), "amenity", "cafe", "Café", GeoPoint(47.500, 8.540)),
            ),
        )
        store.replace(
            "a1",
            100,
            listOf(
                ElementDetails(node(1), mapOf("payment:lightning" to "yes")),
                ElementDetails(OsmId(OsmType.Way, 2), mapOf("currency:XBT" to "yes")),
                ElementDetails(OsmId(OsmType.Relation, 3), mapOf("payment:onchain" to "yes")),
                ElementDetails(OsmId(OsmType.Relation, 4), mapOf("payment:lightning" to "yes")),
                ElementDetails(node(5), mapOf("currency:XBT" to "yes")),
            ),
        )
        // Newer area drops bitcoin tags on way(2) and adds payment:lightning_contactless on node(1).
        store.replace(
            "a2",
            200,
            listOf(
                ElementDetails(node(1), mapOf("payment:lightning_contactless" to "yes")),
                ElementDetails(OsmId(OsmType.Way, 2), mapOf("phone" to "+41 44 000 00 00")),
            ),
        )
        val box = GeoBox(west = 8.53, south = 47.36, east = 8.55, north = 47.38)
        val found = store.bitcoinIn(box).associateBy { it.osmId }
        assertEquals(setOf(node(1), OsmId(OsmType.Relation, 3)), found.keys)
        assertEquals("Café", found[node(1)]?.name)
        assertEquals("Hotel", found[OsmId(OsmType.Relation, 3)]?.name)
    }

    @Test
    fun veganInBoxReadsKeptDetailsNewestFirstAndSkipsStreets() {
        val driver = driver()
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        val store = SqlOfflineDetails(driver)
        index.replace(
            "a1",
            1,
            sequenceOf(
                OfflinePlace("roots", node(1), "amenity", "restaurant", "Restaurant", GeoPoint(47.370, 8.540)),
                OfflinePlace("Café", node(2), "amenity", "cafe", "Café", GeoPoint(47.371, 8.541)),
                OfflinePlace("Bistro", OsmId(OsmType.Way, 3), "amenity", "restaurant", "Restaurant", GeoPoint(47.372, 8.542)),
                OfflinePlace("Street", OsmId(OsmType.Way, 4), "highway", "footway", null, GeoPoint(47.373, 8.543)),
                OfflinePlace("Far", node(5), "amenity", "cafe", "Café", GeoPoint(47.500, 8.540)),
            ),
        )
        store.replace(
            "a1",
            100,
            listOf(
                ElementDetails(node(1), mapOf("diet:vegan" to "only")),
                ElementDetails(node(2), mapOf("diet:vegan" to "yes")),
                ElementDetails(OsmId(OsmType.Way, 3), mapOf("diet:vegan" to "no")),
                ElementDetails(OsmId(OsmType.Way, 4), mapOf("diet:vegan" to "yes")),
                ElementDetails(node(5), mapOf("diet:vegan" to "only")),
            ),
        )
        // Newer area changes node(1) to limited and drops diet:vegan from node(2).
        store.replace(
            "a2",
            200,
            listOf(
                ElementDetails(node(1), mapOf("diet:vegan" to "limited")),
                ElementDetails(node(2), mapOf("phone" to "+41 44 000 00 00")),
            ),
        )
        val box = GeoBox(west = 8.53, south = 47.36, east = 8.55, north = 47.38)
        val found = store.veganIn(box).associateBy { it.osm }
        assertEquals(setOf(node(1)), found.keys)
        assertEquals(Vegan.Limited, found[node(1)]?.vegan)
        assertEquals("roots", found[node(1)]?.name)
    }

    @Test
    fun keepsWikipediaWikidataAndWikivoyageTagsFromOverpassDetails() {
        val driver = driver()
        OfflinePlacesDatabase.Schema.create(driver)
        val store = SqlOfflineDetails(driver)
        store.replace(
            "zh",
            1_000,
            listOf(
                ElementDetails(
                    OsmId(OsmType.Relation, 3768127),
                    mapOf("wikipedia" to "de:Kunsthaus Zürich", "wikidata" to "Q685038", "wikivoyage" to "de:Zürich"),
                ),
            ),
        )
        assertEquals(
            KeptDetails(
                mapOf("wikipedia" to "de:Kunsthaus Zürich", "wikidata" to "Q685038", "wikivoyage" to "de:Zürich"),
                1_000,
                askedPlugs = true,
            ),
            store.detailsOf(OsmId(OsmType.Relation, 3768127)),
        )
    }

    @Test
    fun aVersionFiveDatabaseMarksExistingAreasAsNotHavingPlugColumnsUntilRefetched() {
        val driver = driver("v5.db")
        listOf(
            "CREATE TABLE area (id TEXT NOT NULL PRIMARY KEY, new_data_at INTEGER NOT NULL)",
            "CREATE TABLE place (id INTEGER PRIMARY KEY AUTOINCREMENT, area TEXT NOT NULL, name TEXT NOT NULL, osm_type TEXT, " +
                "osm_id INTEGER, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, category TEXT, lat REAL NOT NULL, lon REAL NOT NULL, " +
                "locality TEXT)",
            "CREATE INDEX place_area ON place(area)",
            "CREATE INDEX place_tag ON place(tag_key, tag_value)",
            "CREATE INDEX place_osm ON place(osm_id, osm_type) WHERE osm_id IS NOT NULL",
            "CREATE INDEX place_point ON place(lat, lon)",
            "CREATE INDEX place_label ON place(lat, lon) WHERE tag_key = 'place'",
            "CREATE TABLE word (word TEXT NOT NULL, place INTEGER NOT NULL)",
            "CREATE INDEX word_word ON word(word)",
            "CREATE INDEX word_place ON word(place)",
            "CREATE TABLE details_area (id TEXT NOT NULL PRIMARY KEY, fetched_at INTEGER NOT NULL)",
            "CREATE TABLE details (area TEXT NOT NULL, osm_type TEXT NOT NULL, osm_id INTEGER NOT NULL, facts TEXT NOT NULL)",
            "CREATE INDEX details_osm ON details(osm_id, osm_type)",
            "CREATE INDEX details_by_area ON details(area)",
            "INSERT INTO details_area VALUES ('old', 100)",
            "INSERT INTO details VALUES ('old', 'Node', 55, '{\"opening_hours\":\"24/7\"}')",
        ).forEach { driver.execute(null, it, 0) }

        OfflinePlacesDatabase.Schema.migrate(driver, 5, OfflinePlacesDatabase.Schema.version)

        val store = SqlOfflineDetails(driver)
        assertEquals(KeptDetails(mapOf("opening_hours" to "24/7"), 100, askedPlugs = false), store.detailsOf(node(55)))
        store.replace("new", 200, listOf(ElementDetails(node(56), mapOf("amenity" to "charging_station"))))
        assertEquals(KeptDetails(mapOf("amenity" to "charging_station"), 200, askedPlugs = true), store.detailsOf(node(56)))
    }

    @Test
    fun readsMotorhomeCampDumpAndWaterSitesFromAreasWithAndWithoutOptionalDetails() {
        val driver = driver("motorhome-area.db")
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        index.replace(
            "ulm",
            100,
            sequenceOf(
                OfflinePlace("Stellplatz", node(10), "tourism", "caravan_site", "Caravan site", GeoPoint(48.401, 9.987)),
                OfflinePlace("Dump", node(11), "amenity", "sanitary_dump_station", "Dump station", GeoPoint(48.402, 9.988)),
                OfflinePlace("Café", node(12), "amenity", "cafe", "Café", GeoPoint(48.403, 9.989)),
                OfflinePlace("Public Tap", node(13), "amenity", "water_point", "Water point", GeoPoint(48.415, 9.989)),
                OfflinePlace("Camp Water", node(14), "amenity", "water_point", "Water point", GeoPoint(48.4012, 9.9872)),
                OfflinePlace("Tagged Water", node(15), "amenity", "water_point", "Water point", GeoPoint(48.425, 9.989)),
                OfflinePlace("No MH Water", node(16), "amenity", "water_point", "Water point", GeoPoint(48.4011, 9.9871)),
            ),
        )
        val details = SqlOfflineDetails(driver)
        details.replace(
            "ulm",
            200,
            listOf(
                ElementDetails(node(10), mapOf("power_supply" to "cee_blue", "fee" to "yes")),
                ElementDetails(node(15), mapOf("caravans" to "yes", "water_point" to "yes")),
                ElementDetails(node(16), mapOf("motorhome" to "no", "water_point" to "yes")),
            ),
        )
        val found = details.timedMotorhomeIn(GeoBox(9.90, 48.35, 10.10, 48.45)).associateBy { it.osm }
        assertEquals(MotorhomeKind.CaravanSite, found[node(10)]?.place?.kind)
        assertEquals(200L, found[node(10)]?.fetchedAt)
        assertEquals("cee_blue", found[node(10)]?.place?.facts?.get("power_supply"))
        assertEquals(MotorhomeKind.DumpStation, found[node(11)]?.place?.kind)
        assertEquals(0L, found[node(11)]?.fetchedAt, "unsynced or unnamed element must keep fetchedAt=0 so region packs win")
        assertNull(found[node(12)])
        assertNull(found[node(13)]?.place, "public untagged water point far from any site must be excluded")
        assertEquals(MotorhomeKind.WaterPoint, found[node(14)]?.place?.kind, "water point within 100 m of site kept")
        assertEquals(MotorhomeKind.WaterPoint, found[node(15)]?.place?.kind, "water point with caravans=yes kept")
        assertNull(found[node(16)]?.place, "water point with motorhome=no excluded even beside a site")

        runBlocking {
            val ulmArea = SearchArea(GeoPoint(48.401, 9.987), zoom = 14.0, halfDiagonalMeters = 1_000.0)
            assertFalse(index.hasFactKeys(setOf("fuel:lpg"), ulmArea)!!)
            assertTrue(index.hasFactKeys(setOf("power_supply"), ulmArea)!!)
        }
    }

    @Test
    fun corruptDatabaseCoordinatesAndNonPositiveOsmIdsAreSkippedWithoutHidingValidRows() {
        val driver = driver("corrupt-details.db")
        OfflinePlacesDatabase.Schema.create(driver)
        driver.execute(null, "INSERT INTO area VALUES ('a1', 1), ('a2', 2)", 0)
        driver.execute(null, "INSERT INTO details_area VALUES ('a1', 100, 1), ('a2', 200, 1)", 0)
        // Newer corrupt rows (fetched_at = 200) must not shadow older valid rows (fetched_at = 100) for node(1) or node(2).
        driver.execute(
            null,
            "INSERT INTO place(area, name, osm_type, osm_id, tag_key, tag_value, category, lat, lon) VALUES " +
                "('a1', 'Valid Cafe', 'Node', 1, 'amenity', 'cafe', 'Café', 47.370, 8.540)," +
                "('a2', 'Corrupt Cafe', 'Node', 1, 'amenity', 'cafe', 'Café', 999.0, 8.540)," +
                "('a2', 'Zero Id', 'Node', 0, 'amenity', 'cafe', 'Café', 47.371, 8.541)," +
                "('a1', 'Valid Camp', 'Node', 2, 'tourism', 'caravan_site', 'Caravan site', 47.372, 8.542)," +
                "('a2', 'Corrupt Camp', 'Node', 2, 'tourism', 'caravan_site', 'Caravan site', 999.0, 8.542)," +
                "('a2', 'Zero Camp', 'Node', 0, 'tourism', 'caravan_site', 'Caravan site', 47.373, 8.543)",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO details VALUES " +
                "('a1', 'Node', 1, '{\"wheelchair\":\"yes\",\"diet:vegan\":\"only\",\"currency:XBT\":\"yes\"}')," +
                "('a2', 'Node', 1, '{\"wheelchair\":\"yes\",\"diet:vegan\":\"only\",\"currency:XBT\":\"yes\"}')," +
                "('a2', 'Node', 0, '{\"wheelchair\":\"yes\",\"diet:vegan\":\"only\",\"currency:XBT\":\"yes\"}')," +
                "('a1', 'Node', 2, '{\"motorhome\":\"yes\"}')," +
                "('a2', 'Node', 2, '{\"motorhome\":\"yes\"}')," +
                "('a2', 'Node', 0, '{\"motorhome\":\"yes\"}')",
            0,
        )
        val store = SqlOfflineDetails(driver)
        val wide = GeoBox(west = -180.0, south = -90.0, east = 180.0, north = 1000.0)
        assertEquals(listOf(node(1)), store.wheelchairIn(wide).map { it.osm })
        assertEquals(listOf(node(1)), store.bitcoinIn(wide).mapNotNull { it.osmId })
        assertEquals(listOf(node(1)), store.veganIn(wide).map { it.osm })
        assertEquals(listOf(node(2)), store.motorhomeIn(wide).map { it.osm })
    }

    @Test
    fun readsSemicolonMotorhomeCampDumpAndWaterSitesFromAreasAndRejectsSubstrings() {
        val driver = driver("motorhome-semicolon-area.db")
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        index.replace(
            "tokyo",
            100,
            sequenceOf(
                OfflinePlace("東京RVパーク", node(201), "tourism", "camp_site;caravan_site", "Campsite", GeoPoint(35.680, 139.760)),
                OfflinePlace("Nairobi Camp", node(202), "tourism", "camp_site; picnic_site", "Campsite", GeoPoint(35.681, 139.761)),
                OfflinePlace("Parque Camper", node(203), "amenity", "parking;sanitary_dump_station", "Parking", GeoPoint(35.682, 139.762)),
                OfflinePlace(
                    "Site Water",
                    node(204),
                    "amenity",
                    "drinking_water;water_point",
                    "Drinking water",
                    GeoPoint(35.6802, 139.7602),
                ),
                OfflinePlace(
                    "Public Water",
                    node(205),
                    "amenity",
                    "drinking_water;water_point",
                    "Drinking water",
                    GeoPoint(35.695, 139.765),
                ),
                OfflinePlace("Tagged Water", node(206), "amenity", "water_point;toilets", "Water point", GeoPoint(35.705, 139.765)),
                OfflinePlace(
                    "Mixed Case Site",
                    node(207),
                    "tourism",
                    "Caravan_Site ; camp_site",
                    "Caravan site",
                    GeoPoint(35.683, 139.763),
                ),
                OfflinePlace("Fake Prefix", node(208), "tourism", "my_caravan_site", "Other", GeoPoint(35.684, 139.764)),
                OfflinePlace("Fake Wildcard", node(209), "tourism", "caravanXsite", "Other", GeoPoint(35.685, 139.765)),
                OfflinePlace("Fake Water", node(210), "amenity", "water_point_extra", "Other", GeoPoint(35.706, 139.766)),
                OfflinePlace("Fake Camp Wildcard", node(211), "tourism", "campXsite", "Other", GeoPoint(35.686, 139.766)),
                OfflinePlace(
                    "Fake Dump Wildcard",
                    node(212),
                    "amenity",
                    "sanitaryXdumpXstation",
                    "Other",
                    GeoPoint(35.687, 139.767),
                ),
                OfflinePlace(
                    "Fake Water Wildcard",
                    node(213),
                    "amenity",
                    "waterXpoint",
                    "Other",
                    GeoPoint(35.707, 139.767),
                ),
                OfflinePlace(
                    "Dump Water",
                    node(214),
                    "amenity",
                    "drinking_water;water_point",
                    "Drinking water",
                    GeoPoint(35.6822, 139.7622),
                ),
            ),
        )
        val details = SqlOfflineDetails(driver)
        details.replace(
            "tokyo",
            200,
            listOf(
                ElementDetails(node(201), mapOf("fee" to "no")),
                ElementDetails(node(206), mapOf("motorhome" to "yes")),
                ElementDetails(node(210), mapOf("motorhome" to "yes")),
                ElementDetails(node(213), mapOf("motorhome" to "yes")),
            ),
        )
        val found = details.timedMotorhomeIn(GeoBox(139.70, 35.65, 139.80, 35.75)).associateBy { it.osm }
        assertEquals(MotorhomeKind.CaravanSite, found[node(201)]?.place?.kind)
        assertEquals(200L, found[node(201)]?.fetchedAt)
        assertEquals("camp_site;caravan_site", found[node(201)]?.place?.facts?.get("tourism"))
        assertEquals("no", found[node(201)]?.place?.facts?.get("fee"))
        assertEquals(MotorhomeKind.CampSite, found[node(202)]?.place?.kind)
        assertEquals(0L, found[node(202)]?.fetchedAt)
        assertEquals(MotorhomeKind.DumpStation, found[node(203)]?.place?.kind)
        assertEquals("parking;sanitary_dump_station", found[node(203)]?.place?.facts?.get("amenity"))
        assertEquals(MotorhomeKind.WaterPoint, found[node(204)]?.place?.kind, "semicolon water point within 100 m of semicolon site kept")
        assertNull(found[node(205)]?.place, "untagged semicolon water point far from any site must be excluded")
        assertEquals(MotorhomeKind.WaterPoint, found[node(206)]?.place?.kind, "vehicle-tagged semicolon water point kept")
        assertEquals(MotorhomeKind.CaravanSite, found[node(207)]?.place?.kind)
        assertNull(found[node(208)])
        assertNull(found[node(209)])
        assertNull(found[node(210)])
        assertNull(found[node(211)])
        assertNull(found[node(212)])
        assertNull(found[node(213)])
        assertEquals(MotorhomeKind.WaterPoint, found[node(214)]?.place?.kind, "semicolon water point within 100 m of semicolon dump kept")

        var capturedSql = ""
        var capturedParams = 0
        var capturedBinders: (SqlPreparedStatement.() -> Unit)? = null
        val capturingDriver =
            object : SqlDriver by driver {
                override fun <R> executeQuery(
                    identifier: Int?,
                    sql: String,
                    mapper: (SqlCursor) -> QueryResult<R>,
                    parameters: Int,
                    binders: (SqlPreparedStatement.() -> Unit)?,
                ): QueryResult<R> {
                    capturedSql = sql
                    capturedParams = parameters
                    capturedBinders = binders
                    return driver.executeQuery(identifier, sql, mapper, parameters, binders)
                }
            }
        val sqlIds =
            OfflinePlacesDatabase(capturingDriver)
                .offlinePlacesQueries
                .motorhomePlacesInBox(35.65, 35.75, 139.70, 139.80)
                .executeAsList()
                .mapNotNull { it.osm_id }
                .toSet()
        for (wildcardId in listOf(209L, 211L, 212L, 213L)) {
            assertFalse(wildcardId in sqlIds, "LIKE must escape '_' so wildcard row $wildcardId does not match")
        }
        val plan =
            driver
                .executeQuery(
                    null,
                    "EXPLAIN QUERY PLAN $capturedSql",
                    { c -> QueryResult.Value(buildList { while (c.next().value) add(c.getString(3).orEmpty()) }) },
                    capturedParams,
                    capturedBinders,
                ).value
        assertTrue(plan.any { "USING INDEX place_point" in it }, "expected place_point bounding-box scan, got $plan")
        assertFalse(plan.any { "USING INDEX place_tag" in it }, "unexpected full-table place_tag scan in $plan")
    }
}
