package to.pubky.maps.offline.regions

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import okio.Path
import okio.Path.Companion.toOkioPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.map.resultOfPin
import to.pubky.maps.map.searchPinFeatures
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.offline.WordSearch
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.KeptDetails
import to.pubky.maps.place.KeptPlaceDetails
import to.pubky.maps.place.OfflineLocality
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchRanking
import to.pubky.maps.search.normalizeForMatch
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Properties
import kotlin.math.roundToLong
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * Tests `<region>.overture.db` reading ([RegionOvertureFile]), multi-region management
 * ([RegionOverture]), shared chain website resolution to `geo:`, hidden place filtering, and
 * combination with OpenStreetMap region search in [OfflineSources].
 */
class RegionOvertureTest {
    private val dir: File = Files.createTempDirectory("region-overture").toFile()
    private val phone = MutableStateFlow(RegionsState(loaded = true))
    private val readers = ArrayList<JdbcSqliteReader>()

    private val overture =
        RegionOverture(
            phone = phone,
            pathOf = { _, file -> File(dir, file.name).toOkioPath() },
            open = { path: Path -> JdbcSqliteReader(path).also { readers += it } },
            lock =
                object : Lock {
                    override fun <T> withLock(block: () -> T): T = synchronized(this, block)
                },
            io = Dispatchers.Unconfined,
        )

    @AfterTest
    fun cleanUp() {
        readers.forEach { runCatching { it.close() } }
        dir.deleteRecursively()
    }

    private val seldwyla =
        SearchArea(
            GeoPoint(47.0005, 8.0005),
            zoom = 15.0,
            halfDiagonalMeters = 1_500.0,
            view = GeoBox(west = 7.985, south = 46.99, east = 8.02, north = 47.012),
        )

    private fun buildOvertureDb(
        name: String,
        entries: List<OvertureFixture>,
    ): File {
        val dbFile = File(dir, name)
        if (dbFile.exists()) dbFile.delete()
        DriverManager.getConnection("jdbc:sqlite:${dbFile.path}", Properties()).use { conn ->
            conn.createStatement().use { st ->
                st.execute("PRAGMA journal_mode = OFF")
                st.execute("PRAGMA synchronous = OFF")
                st.execute("PRAGMA application_id = ${RegionOvertureFile.APPLICATION_ID}")
                st.execute("PRAGMA user_version = ${RegionOvertureFile.FORMAT}")
                st.execute("CREATE TABLE meta (key TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID")
                st.execute("CREATE TABLE kind (id INTEGER PRIMARY KEY, name TEXT NOT NULL, places INTEGER NOT NULL)")
                st.execute(
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, ov_id TEXT NOT NULL, name TEXT NOT NULL, " +
                        "kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, conf INTEGER NOT NULL, " +
                        "locality TEXT, address TEXT, uri TEXT)",
                )
                st.execute("CREATE INDEX place_uri ON place(uri)")
                st.execute("CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)")
                st.execute("CREATE TABLE term (word TEXT NOT NULL PRIMARY KEY, id INTEGER NOT NULL, places INTEGER NOT NULL) WITHOUT ROWID")
                st.execute("CREATE TABLE prefix (prefix TEXT NOT NULL PRIMARY KEY, places INTEGER NOT NULL) WITHOUT ROWID")
                st.execute("CREATE TABLE word (term INTEGER NOT NULL, place INTEGER NOT NULL, PRIMARY KEY (term, place)) WITHOUT ROWID")
                st.execute(
                    "CREATE TABLE place_word (place INTEGER NOT NULL, term INTEGER NOT NULL, PRIMARY KEY (place, term)) WITHOUT ROWID",
                )
                st.execute("CREATE TABLE details (place INTEGER PRIMARY KEY, facts TEXT NOT NULL)")
            }

            val cellSize = 100_000L
            val cellCols = 65_536L

            fun cellOf(
                latE7: Long,
                lonE7: Long,
            ): Long = (latE7 + 900_000_000L) / cellSize * cellCols + (lonE7 + 1_800_000_000L) / cellSize

            val kindIds = LinkedHashMap<String, Long>()
            val kindCounts = LinkedHashMap<Long, Long>()

            data class Prepared(
                val cell: Long,
                val latE7: Long,
                val lonE7: Long,
                val kindId: Long,
                val entry: OvertureFixture,
            )
            val prepared =
                entries
                    .map { e ->
                        val kid = kindIds.getOrPut(e.category) { (kindIds.size + 1).toLong() }
                        kindCounts[kid] = (kindCounts[kid] ?: 0L) + 1L
                        val latE7 = (e.lat * 10_000_000.0).roundToLong()
                        val lonE7 = (e.lon * 10_000_000.0).roundToLong()
                        Prepared(cellOf(latE7, lonE7), latE7, lonE7, kid, e)
                    }.sortedWith(compareBy<Prepared> { it.cell }.thenBy { it.latE7 }.thenBy { it.lonE7 })

            val wordsSet = HashSet<String>()
            val placeWords = ArrayList<Pair<Long, Set<String>>>()

            conn.autoCommit = false
            conn.prepareStatement("INSERT INTO place VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?)").use { psPlace ->
                conn.prepareStatement("INSERT INTO details VALUES (?, ?)").use { psDetails ->
                    var curCell: Long? = null
                    var curFirst = 1L
                    var curCount = 0L
                    val cellRows = ArrayList<Triple<Long, Long, Long>>()
                    prepared.forEachIndexed { i, p ->
                        val id = (i + 1).toLong()
                        if (p.cell != curCell) {
                            curCell?.let { cellRows += Triple(it, curFirst, curCount) }
                            curCell = p.cell
                            curFirst = id
                            curCount = 0L
                        }
                        curCount++
                        psPlace.setLong(1, id)
                        psPlace.setString(2, p.entry.ovId)
                        psPlace.setString(3, p.entry.name)
                        psPlace.setLong(4, p.kindId)
                        psPlace.setLong(5, p.latE7)
                        psPlace.setLong(6, p.lonE7)
                        psPlace.setLong(7, 900L)
                        if (p.entry.locality != null) psPlace.setString(8, p.entry.locality) else psPlace.setNull(8, java.sql.Types.VARCHAR)
                        if (p.entry.address != null) psPlace.setString(9, p.entry.address) else psPlace.setNull(9, java.sql.Types.VARCHAR)
                        if (p.entry.uri != null) psPlace.setString(10, p.entry.uri) else psPlace.setNull(10, java.sql.Types.VARCHAR)
                        psPlace.addBatch()

                        if (p.entry.factsJson != null) {
                            psDetails.setLong(1, id)
                            psDetails.setString(2, p.entry.factsJson)
                            psDetails.addBatch()
                        }

                        val tokens =
                            listOfNotNull(p.entry.name, p.entry.category.replace('_', ' '), p.entry.locality)
                                .flatMap { normalizeForMatch(it).split(' ') }
                                .filter { it.isNotEmpty() }
                                .toSet()
                        wordsSet += tokens
                        placeWords += id to tokens
                    }
                    curCell?.let { cellRows += Triple(it, curFirst, curCount) }
                    psPlace.executeBatch()
                    psDetails.executeBatch()

                    conn.prepareStatement("INSERT INTO cell VALUES (?, ?, ?)").use { psCell ->
                        for ((cid, first, count) in cellRows) {
                            psCell.setLong(1, cid)
                            psCell.setLong(2, first)
                            psCell.setLong(3, count)
                            psCell.addBatch()
                        }
                        psCell.executeBatch()
                    }
                }
            }

            conn.prepareStatement("INSERT INTO kind VALUES (?, ?, ?)").use { psKind ->
                for ((kname, kid) in kindIds) {
                    psKind.setLong(1, kid)
                    psKind.setString(2, kname)
                    psKind.setLong(3, kindCounts.getValue(kid))
                    psKind.addBatch()
                }
                psKind.executeBatch()
            }

            val sortedWords = wordsSet.sorted()
            val termIds = sortedWords.withIndex().associate { (i, w) -> w to (i + 1).toLong() }
            val termCounts = HashMap<Long, Long>()
            val prefixCounts = HashMap<String, Long>()
            conn.prepareStatement("INSERT INTO word VALUES (?, ?)").use { psWord ->
                conn.prepareStatement("INSERT INTO place_word VALUES (?, ?)").use { psPw ->
                    for ((pid, tokens) in placeWords) {
                        val seenPref = HashSet<String>()
                        for (w in tokens) {
                            val tid = termIds.getValue(w)
                            termCounts[tid] = (termCounts[tid] ?: 0L) + 1L
                            psWord.setLong(1, tid)
                            psWord.setLong(2, pid)
                            psWord.addBatch()
                            psPw.setLong(1, pid)
                            psPw.setLong(2, tid)
                            psPw.addBatch()
                            for (len in 1..minOf(3, w.length)) seenPref += w.substring(0, len)
                        }
                        for (pref in seenPref) prefixCounts[pref] = (prefixCounts[pref] ?: 0L) + 1L
                    }
                    psWord.executeBatch()
                    psPw.executeBatch()
                }
            }
            conn.prepareStatement("INSERT INTO term VALUES (?, ?, ?)").use { psTerm ->
                for (w in sortedWords) {
                    val tid = termIds.getValue(w)
                    psTerm.setString(1, w)
                    psTerm.setLong(2, tid)
                    psTerm.setLong(3, termCounts.getValue(tid))
                    psTerm.addBatch()
                }
                psTerm.executeBatch()
            }
            conn.prepareStatement("INSERT INTO prefix VALUES (?, ?)").use { psPrefix ->
                for ((pref, count) in prefixCounts) {
                    psPrefix.setString(1, pref)
                    psPrefix.setLong(2, count)
                    psPrefix.addBatch()
                }
                psPrefix.executeBatch()
            }
            conn.prepareStatement("INSERT INTO meta VALUES (?, ?)").use { psMeta ->
                for ((k, v) in listOf("format" to "1", "source" to "overture@2026-12-16.0", "places" to prepared.size.toString())) {
                    psMeta.setString(1, k)
                    psMeta.setString(2, v)
                    psMeta.addBatch()
                }
                psMeta.executeBatch()
            }
            conn.commit()
        }
        return dbFile
    }

    private fun pack(
        id: String,
        file: File,
        sha: String = "a".repeat(64),
        mapData: Long? = 1_734_300_000_000L,
    ): RegionPack =
        RegionPack(
            id = id,
            name = id,
            ancestors = emptyList(),
            west = 7.9,
            south = 46.9,
            east = 8.2,
            north = 47.1,
            files =
                listOf(
                    PackFile("tiles", "$id.openmaptiles.pmtiles", "https://example.org/$id.pmtiles", 10, "b".repeat(64)),
                    PackFile("overture", file.name, "https://example.org/${file.name}", file.length(), sha),
                ),
            built = 500L,
            mapData = mapData,
            schema = "openmaptiles@3.16.0",
        )

    private data class OvertureFixture(
        val ovId: String,
        val name: String,
        val category: String,
        val lat: Double,
        val lon: Double,
        val locality: String? = null,
        val address: String? = null,
        val uri: String? = null,
        val factsJson: String? = null,
    )

    private val fixtures =
        listOf(
            OvertureFixture(
                ovId = "ov-unique-bakery",
                name = "Bäckerei Muster",
                category = "bakery",
                lat = 47.001,
                lon = 8.001,
                locality = "8999 Seldwyla",
                address = "Marktgasse 5",
                uri = "http://www.x.ch/a?id=3",
                factsJson = """{"website":"http://www.x.ch/a?id=3","phone":"+41 44 111 22 33"}""",
            ),
            OvertureFixture(
                ovId = "ov-migros-1",
                name = "Migros Seldwyla",
                category = "supermarket",
                lat = 47.002,
                lon = 8.002,
                locality = "8999 Seldwyla",
                address = "Bahnhofstrasse 1",
                uri = "geo:47.002,8.002",
                factsJson = """{"website":"https://www.migros.ch/"}""",
            ),
            OvertureFixture(
                ovId = "ov-migros-2",
                name = "Migros Unterwil",
                category = "supermarket",
                lat = 47.003,
                lon = 8.080,
                locality = "8998 Unterwil",
                address = "Dorfplatz 3",
                uri = "geo:47.003,8.08",
                factsJson = """{"website":"http://migros.ch"}""",
            ),
            OvertureFixture(
                ovId = "ov-no-website",
                name = "Kiosk am Gleis",
                category = "kiosk",
                lat = 47.0015,
                lon = 8.0015,
                locality = "8999 Seldwyla",
                uri = "geo:47.0015,8.0015",
                factsJson = """{"phone":"+41 44 999 00 00"}""",
            ),
            OvertureFixture(
                ovId = "ov-coloc-1",
                name = "Institute Alpha",
                category = "college_university",
                lat = 47.0018,
                lon = 8.0018,
                locality = "8999 Seldwyla",
                uri = null,
                factsJson = """{"phone":"+41 44 200 00 01"}""",
            ),
            OvertureFixture(
                ovId = "ov-coloc-2",
                name = "Institute Beta",
                category = "college_university",
                lat = 47.0018,
                lon = 8.0018,
                locality = "8999 Seldwyla",
                uri = null,
                factsJson = """{"phone":"+41 44 200 00 02"}""",
            ),
        )

    @Test
    fun rejectsNonOvertureWrongVersionOrMissingUriColumn() {
        val wrongApp = File(dir, "wrong.overture.db")
        DriverManager.getConnection("jdbc:sqlite:${wrongApp.path}", Properties()).use { conn ->
            conn.createStatement().execute("PRAGMA application_id = 12345; CREATE TABLE x(a INT)")
        }
        assertFailsWith<RegionSearchFormatException> {
            RegionOvertureFile.open(JdbcSqliteReader(wrongApp.toOkioPath()))
        }

        val noUriColumn = File(dir, "no-uri.overture.db")
        DriverManager.getConnection("jdbc:sqlite:${noUriColumn.path}", Properties()).use { conn ->
            conn.createStatement().use { st ->
                st.execute("PRAGMA application_id = ${RegionOvertureFile.APPLICATION_ID}")
                st.execute("PRAGMA user_version = ${RegionOvertureFile.FORMAT}")
                st.execute("CREATE TABLE meta (key TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID")
                st.execute("CREATE TABLE kind (id INTEGER PRIMARY KEY, name TEXT NOT NULL, places INTEGER NOT NULL)")
                st.execute(
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, ov_id TEXT NOT NULL, name TEXT NOT NULL, " +
                        "kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, conf INTEGER NOT NULL, " +
                        "locality TEXT, address TEXT)",
                )
                st.execute("CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)")
                st.execute("CREATE TABLE term (word TEXT NOT NULL PRIMARY KEY, id INTEGER NOT NULL, places INTEGER NOT NULL) WITHOUT ROWID")
                st.execute("CREATE TABLE prefix (prefix TEXT NOT NULL PRIMARY KEY, places INTEGER NOT NULL) WITHOUT ROWID")
                st.execute("CREATE TABLE word (term INTEGER NOT NULL, place INTEGER NOT NULL, PRIMARY KEY (term, place)) WITHOUT ROWID")
                st.execute(
                    "CREATE TABLE place_word (place INTEGER NOT NULL, term INTEGER NOT NULL, PRIMARY KEY (place, term)) WITHOUT ROWID",
                )
                st.execute("CREATE TABLE details (place INTEGER PRIMARY KEY, facts TEXT NOT NULL)")
            }
        }
        assertFailsWith<RegionSearchFormatException> {
            RegionOvertureFile.open(JdbcSqliteReader(noUriColumn.toOkioPath()))
        }
    }

    @Test
    fun searchesPlacesAndUsesStoredUriAsIs() {
        val dbFile = buildOvertureDb("seldwyla.overture.db", fixtures)
        val file = RegionOvertureFile.open(JdbcSqliteReader(dbFile.toOkioPath()))
        try {
            val bakery = WordSearch(file).search("muster", seldwyla).single()
            assertEquals("ov-unique-bakery", bakery.overtureId)
            assertEquals("Bakery", bakery.category)
            assertEquals("Marktgasse 5", bakery.address)
            assertEquals("8999 Seldwyla", bakery.locality)
            assertEquals("http://www.x.ch/a?id=3", bakery.uri, "stored website URI is used unchanged")
            assertEquals("ov-unique-bakery", file.findPlace("http://www.x.ch/a?id=3")?.overtureId)

            val migros = WordSearch(file).search("migros", seldwyla)
            assertEquals(2, migros.size)
            assertEquals("geo:47.002,8.002", migros.first().uri)
            assertEquals("ov-migros-1", file.findPlace("geo:47.002,8.002")?.overtureId)
            // Chain branches still retain their website inside details for the place page row.
            assertEquals("https://www.migros.ch/", file.detailsOf("ov-migros-1", GeoPoint(47.002, 8.002))?.get("website"))
            assertEquals("+41 44 111 22 33", file.detailsOf("ov-unique-bakery", GeoPoint(47.001, 8.001))?.get("phone"))

            val kiosk = WordSearch(file).search("kiosk", seldwyla).single()
            assertEquals("geo:47.0015,8.0015", kiosk.uri)
        } finally {
            file.close()
        }
    }

    @Test
    fun regionOvertureHidesMarkedPlacesClosesRemovedRegionsAndJoinsOfflineSources() {
        val dbFile = buildOvertureDb("seldwyla.overture.db", fixtures)
        phone.value = RegionsState(loaded = true, installed = listOf(pack("seldwyla", dbFile)))

        val all = runBlocking { overture.search("migros", seldwyla) }.orEmpty()
        assertEquals(listOf("ov-migros-1", "ov-migros-2"), all.map { it.overtureId })

        val hidden = runBlocking { overture.search("migros", seldwyla, hiddenIds = setOf("ov-migros-1")) }.orEmpty()
        assertEquals(listOf("ov-migros-2"), hidden.map { it.overtureId })

        val details = overture.detailsOfOverture("ov-unique-bakery", GeoPoint(47.001, 8.001))
        assertEquals("+41 44 111 22 33", details?.facts?.get("phone"))
        assertEquals(1_734_300_000_000L, details?.fetchedAt)

        val osmPlace = OfflinePlace("Café OSM", OsmId(OsmType.Node, 1), "amenity", "cafe", "Café", GeoPoint(47.0008, 8.0008))
        val sources =
            OfflineSources(
                regions =
                    RegionSearch(
                        phone = MutableStateFlow(RegionsState(loaded = true)),
                        pathOf = { _, _ -> null },
                        open = { error("no search db") },
                        lock =
                            object : Lock {
                                override fun <T> withLock(block: () -> T): T = synchronized(this, block)
                            },
                    ),
                areas = OfflinePlaceSearch { _, _ -> listOf(osmPlace) },
                areaDetails = KeptPlaceDetails { null },
                areaLocalities = OfflineLocality { _, _, _ -> null },
                overture = overture,
                hiddenOverture = { setOf("ov-migros-1") },
            )
        val combined = runBlocking { sources.search("migros", seldwyla) }.orEmpty()
        assertEquals(listOf(osmPlace.name, "Migros Unterwil"), combined.map { it.name })
        assertEquals("+41 44 111 22 33", sources.detailsOfOverture("ov-unique-bakery", GeoPoint(47.001, 8.001))?.facts?.get("phone"))
        assertNull(sources.detailsOfOverture("ov-missing", GeoPoint(47.001, 8.001)))

        val byWebsite = runBlocking { sources.overturePlace("http://www.x.ch/a?id=3") }
        assertEquals("ov-unique-bakery", byWebsite?.overtureId)
        assertEquals(PlaceSource.Overture, byWebsite?.source)
        assertEquals(true, byWebsite?.hasPubkyUri)

        val byGeo = runBlocking { sources.overturePlace("geo:47.002,8.002") }
        assertEquals("ov-migros-1", byGeo?.overtureId)

        phone.value = RegionsState(loaded = true)
        overture.closeGone()
        assertTrue(readers.single().closed)
        assertNull(runBlocking { overture.search("migros", seldwyla) })
    }

    @Test
    fun targetStaysIdenticalWithOneAndTwoRegionsInstalled() {
        val seldwylaDb = buildOvertureDb("seldwyla.overture.db", fixtures)
        phone.value = RegionsState(loaded = true, installed = listOf(pack("seldwyla", seldwylaDb)))
        val withOne = runBlocking { overture.search("muster", seldwyla) }.orEmpty().single()
        assertEquals("http://www.x.ch/a?id=3", withOne.uri)

        val nachbarDb =
            buildOvertureDb(
                "nachbar.overture.db",
                listOf(
                    OvertureFixture(
                        ovId = "ov-nachbar-bakery",
                        name = "Bäckerei Muster Filiale",
                        category = "bakery",
                        lat = 47.05,
                        lon = 8.05,
                        locality = "8997 Nachbar",
                        uri = "http://www.x.ch/a?id=3",
                        factsJson = """{"website":"http://www.x.ch/a?id=3"}""",
                    ),
                ),
            )
        phone.value = RegionsState(loaded = true, installed = listOf(pack("seldwyla", seldwylaDb), pack("nachbar", nachbarDb)))

        val withTwo = runBlocking { overture.search("muster", seldwyla) }.orEmpty()
        assertEquals("http://www.x.ch/a?id=3", withTwo.first { it.overtureId == "ov-unique-bakery" }.uri)
        val reopened = runBlocking { overture.findPlace("http://www.x.ch/a?id=3") }
        assertEquals("http://www.x.ch/a?id=3", reopened?.uri)
    }

    @Test
    fun twoCoLocatedPlacesWithNullUriStayDistinctRowsAndPins() {
        val dbFile = buildOvertureDb("seldwyla.overture.db", fixtures)
        phone.value = RegionsState(loaded = true, installed = listOf(pack("seldwyla", dbFile)))

        val found = runBlocking { overture.search("institute", seldwyla) }.orEmpty()
        assertEquals(listOf("ov-coloc-1", "ov-coloc-2"), found.map { it.overtureId })
        assertTrue(found.all { it.uri == null })

        val ranked = SearchRanking.rank("institute", seldwyla, emptyList(), emptyList(), found)
        assertEquals(2, ranked.size)
        assertEquals(listOf("overture:ov-coloc-1", "overture:ov-coloc-2"), ranked.map { it.place.uri })
        assertTrue(ranked.all { !it.place.hasPubkyUri })

        val pins = searchPinFeatures(ranked, selected = null).features
        assertEquals(2, pins.size)
        assertEquals(ranked[0], resultOfPin(listOf(pins[0].properties), ranked))
        assertEquals(ranked[1], resultOfPin(listOf(pins[1].properties), ranked))
    }

    @Test
    fun corruptCoordinatesInOvertureFileAreSkippedWithoutCrashing() {
        val mixed =
            fixtures +
                OvertureFixture(
                    ovId = "ov-corrupt-bakery",
                    name = "Bäckerei Muster Corrupt",
                    category = "bakery",
                    lat = 95.0,
                    lon = 8.001,
                    locality = "8999 Seldwyla",
                    uri = "https://corrupt.example/bakery",
                )
        val dbFile = buildOvertureDb("corrupt.overture.db", mixed)
        phone.value = RegionsState(loaded = true, installed = listOf(pack("corrupt", dbFile)))

        val found = runBlocking { overture.search("muster", seldwyla) }.orEmpty()
        assertEquals(listOf("ov-unique-bakery"), found.map { it.overtureId })
        assertNull(runBlocking { overture.findPlace("https://corrupt.example/bakery") })
    }

    @Test
    fun antimeridianSearchRanksNearestAcrossDatelineAndSplitsCrossingBoxes() {
        val fijiFixtures =
            listOf(
                OvertureFixture(
                    ovId = "ov-fiji-edge",
                    name = "Kava House",
                    category = "cafe",
                    lat = -16.8,
                    lon = 179.998,
                    locality = "Taveuni",
                    uri = "geo:-16.8,179.998",
                    factsJson = """{"phone":"+679 111"}""",
                ),
                OvertureFixture(
                    ovId = "ov-fiji-kind",
                    name = "Bistro Dateline",
                    category = "kava_bar",
                    lat = -16.8,
                    lon = 179.99,
                    locality = "Taveuni",
                ),
                OvertureFixture(
                    ovId = "ov-fiji-far",
                    name = "Kava Far",
                    category = "cafe",
                    lat = -16.8,
                    lon = 178.2,
                    locality = "Suva",
                ),
                OvertureFixture(
                    ovId = "ov-fiji-west",
                    name = "Kava West",
                    category = "cafe",
                    lat = -16.8,
                    lon = -179.997,
                    locality = "Taveuni",
                ),
                OvertureFixture(
                    ovId = "ov-fiji-west-2",
                    name = "Kava Reef",
                    category = "cafe",
                    lat = -16.8,
                    lon = -179.95,
                    locality = "Taveuni",
                ),
            )
        val dbFile = buildOvertureDb("fiji-both.overture.db", fijiFixtures)
        val file = RegionOvertureFile.open(JdbcSqliteReader(dbFile.toOkioPath()))
        try {
            val atWest = GeoPoint(-16.8, -179.998)
            assertEquals(listOf("ov-fiji-west"), file.from("kava", atWest, limit = 1).map { it.overtureId })
            assertEquals(
                listOf("ov-fiji-west", "ov-fiji-edge", "ov-fiji-kind", "ov-fiji-west-2", "ov-fiji-far"),
                file.from("kava", atWest, limit = 10).map { it.overtureId },
            )
            assertEquals(listOf("ov-fiji-west"), file.exact("cafe", atWest, limit = 1).map { it.overtureId })

            // Single-hemisphere box queried from the opposite side of ±180° still ranks nearest the dateline first.
            val easternBox = GeoBox(west = 178.0, south = -17.0, east = 180.0, north = -16.5)
            assertEquals(listOf("ov-fiji-edge"), file.fromIn("kava", easternBox, atWest, limit = 1).map { it.overtureId })
            assertEquals(listOf("ov-fiji-edge"), file.exactIn("cafe", easternBox, atWest, limit = 1).map { it.overtureId })

            // Crossing box (west > east) and unwrapped box (east > 180°) both sum cells and merge top-limit rows from both sides.
            val crossingBox = GeoBox(west = 179.5, south = -17.0, east = -179.5, north = -16.5)
            val unwrappedBox = GeoBox(west = 179.5, south = -17.0, east = 180.5, north = -16.5)
            assertEquals(4L, file.countIn(crossingBox))
            assertEquals(4L, file.countIn(unwrappedBox))
            assertEquals(
                listOf("ov-fiji-west", "ov-fiji-edge"),
                file.fromIn("kava", crossingBox, atWest, limit = 2).map { it.overtureId },
            )
            assertEquals(
                listOf("ov-fiji-west", "ov-fiji-edge"),
                file.exactIn("cafe", crossingBox, atWest, limit = 2).map { it.overtureId },
            )
            assertEquals(
                listOf("ov-fiji-west", "ov-fiji-edge"),
                file.fromWithin("kava", crossingBox, atWest, limit = 2).map { it.overtureId },
            )
            assertEquals(
                listOf("ov-fiji-edge", "ov-fiji-west"),
                file.fromIn("kava", unwrappedBox, GeoPoint(-16.8, 179.999), limit = 2).map { it.overtureId },
            )
        } finally {
            file.close()
        }
    }

    @Test
    fun antimeridianCoversAndDetailsOfReachAcrossDatelineAndClampPoles() {
        val eastDb =
            buildOvertureDb(
                "fiji-east-details.overture.db",
                listOf(
                    OvertureFixture(
                        ovId = "ov-fiji-east",
                        name = "East Side",
                        category = "cafe",
                        lat = -16.8,
                        lon = 179.998,
                        factsJson = """{"phone":"+679 111"}""",
                    ),
                ),
            )
        val westDb =
            buildOvertureDb(
                "fiji-west-details.overture.db",
                listOf(
                    OvertureFixture(
                        ovId = "ov-fiji-west",
                        name = "West Side",
                        category = "cafe",
                        lat = -16.8,
                        lon = -179.998,
                        factsJson = """{"phone":"+679 222"}""",
                    ),
                ),
            )
        val wrappingMetaDb =
            buildOvertureDb(
                "fiji-wrapping-meta.overture.db",
                listOf(
                    OvertureFixture(
                        ovId = "ov-wrap-east",
                        name = "Wrap East",
                        category = "cafe",
                        lat = -16.8,
                        lon = 179.9,
                        factsJson = """{"phone":"+679 333"}""",
                    ),
                    OvertureFixture(
                        ovId = "ov-wrap-west",
                        name = "Wrap West",
                        category = "cafe",
                        lat = -16.8,
                        lon = -179.9,
                        factsJson = """{"phone":"+679 444"}""",
                    ),
                ),
            ).also { dbFile ->
                DriverManager.getConnection("jdbc:sqlite:${dbFile.path}", Properties()).use { conn ->
                    conn.prepareStatement("INSERT OR REPLACE INTO meta VALUES (?, ?)").use { ps ->
                        for ((k, v) in listOf(
                            "west" to "1795000000",
                            "south" to "-170000000",
                            "east" to "-1795000000",
                            "north" to "-165000000",
                        )) {
                            ps.setString(1, k)
                            ps.setString(2, v)
                            ps.addBatch()
                        }
                        ps.executeBatch()
                    }
                }
            }
        val poleDb =
            buildOvertureDb(
                "pole-details.overture.db",
                listOf(
                    OvertureFixture(
                        ovId = "ov-pole",
                        name = "North Camp",
                        category = "camp_site",
                        lat = 89.999,
                        lon = -179.8,
                        factsJson = """{"phone":"+47 999"}""",
                    ),
                    OvertureFixture(
                        ovId = "ov-south-pole",
                        name = "South Camp",
                        category = "camp_site",
                        lat = -89.999,
                        lon = 10.0,
                    ),
                ),
            )

        val eastFile = RegionOvertureFile.open(JdbcSqliteReader(eastDb.toOkioPath()))
        val westFile = RegionOvertureFile.open(JdbcSqliteReader(westDb.toOkioPath()))
        val wrapFile = RegionOvertureFile.open(JdbcSqliteReader(wrappingMetaDb.toOkioPath()))
        val poleFile = RegionOvertureFile.open(JdbcSqliteReader(poleDb.toOkioPath()))
        try {
            val westQueryPoint = GeoPoint(-16.8, -179.998)
            assertTrue(eastFile.covers(westQueryPoint))
            assertFalse(eastFile.covers(GeoPoint(-16.8, -179.9)))
            assertEquals("+679 111", eastFile.detailsOf("ov-fiji-east", westQueryPoint)?.get("phone"))

            val eastQueryPoint = GeoPoint(-16.8, 179.998)
            assertTrue(westFile.covers(eastQueryPoint))
            assertFalse(westFile.covers(GeoPoint(-16.8, 179.9)))
            assertEquals("+679 222", westFile.detailsOf("ov-fiji-west", eastQueryPoint)?.get("phone"))

            // Explicit meta bounds with west > east work across covers, countIn, search, and detailsOf.
            assertTrue(wrapFile.covers(GeoPoint(-16.8, 179.8)))
            assertTrue(wrapFile.covers(GeoPoint(-16.8, -179.8)))
            assertFalse(wrapFile.covers(GeoPoint(-16.8, 0.0)))
            assertEquals(2L, wrapFile.countIn(GeoBox(west = -180.0, south = -17.0, east = 180.0, north = -16.5)))
            assertEquals("+679 333", wrapFile.detailsOf("ov-wrap-east", GeoPoint(-16.8, 179.9))?.get("phone"))
            assertEquals("+679 444", wrapFile.detailsOf("ov-wrap-west", GeoPoint(-16.8, -179.9))?.get("phone"))

            // Near-pole detailsOf crosses ±180° when cos(lat) widens lon, and out-of-range pole boxes clamp cleanly.
            assertEquals("+47 999", poleFile.detailsOf("ov-pole", GeoPoint(89.999, 179.8))?.get("phone"))
            val overNorth = GeoBox(west = 179.0, south = 89.9, east = -179.0, north = 95.0)
            assertEquals(1L, poleFile.countIn(overNorth))
            assertEquals(listOf("ov-pole"), poleFile.fromIn("north", overNorth, GeoPoint(89.999, 179.8), limit = 5).map { it.overtureId })
            val overSouth = GeoBox(west = 9.0, south = -95.0, east = 11.0, north = -89.9)
            assertEquals(1L, poleFile.countIn(overSouth))
            assertEquals(
                listOf("ov-south-pole"),
                poleFile.fromWithin("south", overSouth, GeoPoint(-89.999, 10.0), limit = 5).map { it.overtureId },
            )
        } finally {
            eastFile.close()
            westFile.close()
            wrapFile.close()
            poleFile.close()
        }

        phone.value = RegionsState(loaded = true, installed = listOf(pack("fiji-west", westDb)))
        assertEquals("+679 222", overture.detailsOfOverture("ov-fiji-west", GeoPoint(-16.8, 179.998))?.facts?.get("phone"))
    }

    @Test
    fun emptyOrBeyondThePoleBoxesHoldNoPlaces() {
        val dbFile =
            buildOvertureDb(
                "empty-boxes.overture.db",
                listOf(
                    OvertureFixture(ovId = "ov-row", name = "Kava Row", category = "cafe", lat = -16.8, lon = 179.0),
                    OvertureFixture(ovId = "ov-north", name = "Kava North", category = "cafe", lat = 90.0, lon = 10.0),
                    OvertureFixture(ovId = "ov-south", name = "Kava South", category = "cafe", lat = -90.0, lon = 10.0),
                ),
            )
        val file = RegionOvertureFile.open(JdbcSqliteReader(dbFile.toOkioPath()))
        try {
            // Inverted (north below south, as two boxes that do not meet give), wholly beyond a pole, and NaN latitudes:
            // none of them is a row at the clamped latitude. NaN longitudes hold no column either.
            val empty =
                listOf(
                    GeoBox(west = 178.0, south = -16.8, east = 180.0, north = -17.0),
                    GeoBox(west = 178.5, south = -16.8, east = -179.5, north = -17.0),
                    GeoBox(west = 9.0, south = 95.0, east = 11.0, north = 100.0),
                    GeoBox(west = 9.0, south = -100.0, east = 11.0, north = -95.0),
                    GeoBox(west = 9.0, south = Double.NaN, east = 11.0, north = 95.0),
                    GeoBox(west = Double.NaN, south = -17.0, east = 180.0, north = -16.0),
                    GeoBox(west = 178.0, south = -17.0, east = Double.NaN, north = -16.0),
                )
            for (box in empty) {
                val at = GeoPoint(-16.8, 179.0)
                assertEquals(0L, file.countIn(box), "countIn $box")
                assertEquals(emptyList(), file.fromIn("kava", box, at, limit = 5).map { it.overtureId }, "fromIn $box")
                assertEquals(emptyList(), file.exactIn("cafe", box, at, limit = 5).map { it.overtureId }, "exactIn $box")
                assertEquals(emptyList(), file.fromWithin("kava", box, at, limit = 5).map { it.overtureId }, "fromWithin $box")
            }

            // A box reaching over a pole still holds what lies on its globe side.
            val overNorth = GeoBox(west = 9.0, south = 89.0, east = 11.0, north = 95.0)
            assertEquals(1L, file.countIn(overNorth))
            assertEquals(listOf("ov-north"), file.fromIn("kava", overNorth, GeoPoint(90.0, 10.0), limit = 5).map { it.overtureId })
            assertEquals(listOf("ov-north"), file.fromWithin("kava", overNorth, GeoPoint(90.0, 10.0), limit = 5).map { it.overtureId })
            assertEquals(listOf("ov-north"), file.exactIn("cafe", overNorth, GeoPoint(90.0, 10.0), limit = 5).map { it.overtureId })
            val overSouth = GeoBox(west = 9.0, south = -95.0, east = 11.0, north = -89.0)
            assertEquals(1L, file.countIn(overSouth))
            assertEquals(listOf("ov-south"), file.fromIn("kava", overSouth, GeoPoint(-90.0, 10.0), limit = 5).map { it.overtureId })
            // A box of one latitude, the poles' rows included, is a row and not empty.
            val rows =
                mapOf(
                    GeoBox(west = 178.0, south = -16.8, east = 180.0, north = -16.8) to "ov-row",
                    GeoBox(west = 9.0, south = 90.0, east = 11.0, north = 90.0) to "ov-north",
                    GeoBox(west = 9.0, south = -90.0, east = 11.0, north = -90.0) to "ov-south",
                )
            for ((row, id) in rows) {
                val at = GeoPoint(row.south, 10.0)
                assertEquals(1L, file.countIn(row), "countIn $row")
                assertEquals(listOf(id), file.fromIn("kava", row, at, limit = 5).map { it.overtureId }, "fromIn $row")
                assertEquals(listOf(id), file.fromWithin("kava", row, at, limit = 5).map { it.overtureId }, "fromWithin $row")
            }
        } finally {
            file.close()
        }
    }
}
