package to.pubky.maps.offline.regions

import okio.Path.Companion.toOkioPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.Localities
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.WordSearch
import to.pubky.maps.offline.wordsOf
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MotorhomeKind
import to.pubky.maps.place.Vegan
import to.pubky.maps.place.Wheelchair
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.SearchArea
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * A region's search file as the pipeline writes it (the made-up region Seldwyla, built by the
 * pipeline's tool), read on this machine's SQLite: search by the words of names, kinds and towns,
 * houses by street and number, details and district and town.
 */
class RegionSearchFileTest {
    private val dir: File = Files.createTempDirectory("region-search").toFile()
    private val reader = JdbcSqliteReader(SELDWYLA)
    private val file = RegionSearchFile.open(reader)

    @AfterTest
    fun cleanUp() {
        runCatching { file.close() }
        dir.deleteRecursively()
    }

    /** The map on Seldwyla's old town; the village Unterwil, 6 km east, is out of view. */
    private val seldwyla =
        SearchArea(
            GeoPoint(47.0005, 8.0005),
            zoom = 15.0,
            halfDiagonalMeters = 1_500.0,
            view = GeoBox(west = 7.985, south = 46.99, east = 8.02, north = 47.012),
        )
    private val unterwil = SearchArea(GeoPoint(47.0001, 8.0800), zoom = 15.0, halfDiagonalMeters = 1_500.0)

    private fun search(
        query: String,
        area: SearchArea = seldwyla,
    ): List<OfflinePlace> = WordSearch(file).search(query, area)

    private fun node(id: Long) = OsmId(OsmType.Node, id)

    private fun way(id: Long) = OsmId(OsmType.Way, id)

    @Test
    fun aPlaceIsFoundByTheWordsOfItsName() {
        val found = search("stubli")
        assertEquals(listOf(node(10), node(19)), found.map { it.osm }, "the one in view first")
        val cafe = found.first()
        assertEquals("Café Zürcher Stübli", cafe.name)
        assertEquals(listOf("amenity", "cafe", "Café"), listOf(cafe.key, cafe.value, cafe.category))
        assertEquals(GeoPoint(47.0012, 8.0012), cafe.point)
        assertEquals("Altstadt, Seldwyla", cafe.locality)
        assertEquals("Bahnhofstrasse 12, 8999 Seldwyla", cafe.address)
        assertEquals("Hinterwil, Unterwil", found[1].locality)
        assertNull(found[1].address)
        assertEquals(found, search("STÜBLI  zürcher"), "accents, case and the order of the words do not matter")
        assertEquals(found, search("Stüb zur"), "a word may be typed in part")
        assertEquals(emptyList(), search("tubli"), "but from its start")
        assertEquals(emptyList(), search("stubli krone"), "and every word must match")
    }

    @Test
    fun theNearestComeFirstFromWhereTheMapIs() {
        assertEquals(listOf(node(19), node(10)), search("stubli", unterwil).map { it.osm })
    }

    @Test
    fun aPlaceIsFoundByItsOtherNames() {
        assertEquals(listOf("Zum Löwen"), search("lion").map { it.name })
        assertEquals(listOf("Zum Löwen"), search("the lion").map { it.name })
        assertEquals("Seldwyla", search("seldvile").single().name)
        assertEquals(listOf("place", "town"), search("seldwyl town").first().let { listOf(it.key, it.value) })
    }

    @Test
    fun aPlaceIsFoundByItsKindInTheAppsWords() {
        assertEquals(listOf(node(10), node(19)), search("cafe").map { it.osm })
        assertEquals(listOf("Gasthaus Krone"), search("restaurant").map { it.name })
        assertEquals(listOf("Bäckerei Weiß"), search("bakery").map { it.name })
        assertEquals(listOf("Zum Löwen"), search("pub").map { it.name })
        assertEquals(listOf("Museum Seldwyla"), search("museum").map { it.name })
        assertEquals(listOf("Seldwyla, Bahnhof"), search("bus stop").map { it.name })
        assertEquals(listOf("Gasthaus Krone"), search("krone restaurant").map { it.name }, "a name and a kind together")
        assertEquals(listOf(way(100)), search("restaurant").map { it.osm }, "a place drawn as a building is its way")
        assertEquals(listOf(OsmId(OsmType.Relation, 200)), search("museum").map { it.osm })
    }

    @Test
    fun aStreetIsOnePlaceInEachTown() {
        val found = search("bahnhofstrasse")
        assertEquals(listOf(way(111), way(113)), found.map { it.osm })
        assertEquals(listOf("Altstadt, Seldwyla", "Hinterwil, Unterwil"), found.map { it.locality })
        assertEquals(listOf("Street", "Street"), found.map { it.category })
        assertEquals(listOf("street", "street"), found.map { it.photonType })
        assertEquals(setOf("Bahnhofstrasse", "Hauptstrasse", "Uferweg"), search("street").map { it.name }.toSet())
        assertEquals(6, search("street").size)
        assertEquals(listOf("River"), search("wyl").map { it.category })
    }

    @Test
    fun aTownsNameNarrowsTheSearchToIt() {
        assertEquals(listOf(node(19)), search("stubli unterwil").map { it.osm })
        assertEquals(listOf(way(113)), search("bahnhofstrasse unterwil").map { it.osm })
        assertEquals(listOf(node(10)), search("cafe altstadt").map { it.osm })
    }

    @Test
    fun aPlaceNamedAsTypedComesFirstAndATownsLabelIsFound() {
        val found = search("seldwyla")
        assertEquals(setOf(node(1), node(17)), found.take(2).map { it.osm }.toSet(), "the town and its station are named so")
        assertTrue(found.size >= 5, "and the places with the town in their name follow: $found")
        assertTrue(found.all { place -> wordsOf(place).any { it.startsWith("seldwyl") } })
        val town = found.first { it.osm == node(1) }
        assertEquals("city", town.photonType)
        assertNull(town.locality, "a town is not in itself")
    }

    @Test
    fun nothingMatchesNothing() {
        assertEquals(emptyList(), search("xyzzy"))
        assertEquals(emptyList(), search("   "))
        assertEquals(emptyList(), search("?!"))
    }

    /** The houses alone; what comes with them (the places at their address, their street) is [withHouses]. */
    private fun houses(vararg words: String) = file.houses(words.toList(), seldwyla.centre, 10).filter { it.house }

    private fun withHouses(vararg words: String) = file.houses(words.toList(), seldwyla.centre, 10).filterNot { it.house }

    @Test
    fun theHousesComeWithThePlacesAtTheirAddressAndTheirStreet() {
        // "Bahnhofstrasse 12" is also the café there and the street: a person who types an address means them too.
        val found = withHouses("bahnhofstrasse", "12")
        assertEquals(listOf("Café Zürcher Stübli", "Bahnhofstrasse"), found.map { it.name })
        assertEquals(node(10), found[0].osm)
        assertEquals("Bahnhofstrasse 12, 8999 Seldwyla", found[0].address)
        assertEquals(listOf("highway", "Altstadt, Seldwyla"), listOf(found[1].key, found[1].locality), "the street nearest the first house")
        assertEquals(found, withHouses("12", "bahnhofstr"), "however the address is typed")
        // The inn whose address the house is; Seldwyla's Kirchgasse is no street of its own in the file.
        assertEquals(listOf("Gasthaus Krone"), withHouses("kirchgasse", "3").map { it.name })
        // Another number of the street: its houses, the street, and no place of number 12.
        assertEquals(listOf("Bahnhofstrasse"), withHouses("bahnhofstrasse", "10").map { it.name })
        assertEquals(emptyList(), withHouses("bahnhofstrasse", "99"), "no house, nothing with it")
        assertEquals(emptyList(), withHouses("bahnhofstrasse"))
    }

    @Test
    fun aHouseIsFoundByItsStreetAndNumber() {
        val found = houses("bahnhofstrasse", "12")
        // The nearest first. The first is the café's address and no element of its own: the café is
        // listed under its name, and a house's row must not open the café's page.
        assertEquals(listOf(null, node(34)), found.map { it.osm })
        val house = found.first()
        assertEquals("Bahnhofstrasse 12", house.name)
        assertEquals("8999 Seldwyla", house.address)
        assertEquals("Altstadt, Seldwyla", house.locality)
        assertEquals(GeoPoint(47.0012, 8.0012), house.point)
        assertTrue(house.house)
        assertEquals("house", house.photonType)
        assertNull(house.category)
        assertEquals("8998 Unterwil", found[1].address)
        assertEquals(found, houses("12", "bahnhofstrasse"), "the number may come first")
        assertEquals(found, houses("bahnhofstr", "12"), "and the street be typed in part")
    }

    @Test
    fun aTownOrPostcodeNarrowsTheHouses() {
        assertEquals(listOf(node(34)), houses("bahnhofstrasse", "12", "unterwil").map { it.osm })
        assertEquals(listOf(node(34)), houses("8998", "bahnhofstrasse", "12").map { it.osm }, "a postcode is no house number here")
        assertEquals(listOf("8999 Seldwyla"), houses("bahnhofstrasse", "12", "altstadt").map { it.address }, "the district the labels give")
        // "Hinterwil" is a hamlet and, in addresses, a street of its own: either word may be the street.
        assertEquals(listOf(node(34)), houses("bahnhofstrasse", "12", "hinterwil").map { it.osm })
        assertEquals(listOf(node(34)), houses("hinterwil", "bahnhofstrasse", "12").map { it.osm })
        assertEquals(emptyList(), houses("bahnhofstrasse", "12", "oberdorf").map { it.osm })
    }

    @Test
    fun housesOfEveryKindOfAddress() {
        assertEquals(listOf(node(31)), houses("bahnhofstrasse", "12a").map { it.osm })
        assertEquals(listOf(node(30)), houses("bahnhofstrasse", "10").map { it.osm })
        assertEquals(listOf(way(130)), houses("kirchgasse", "5").map { it.osm }, "the building before its entrance")
        assertEquals(listOf("Kirchgasse 3"), houses("kirchgasse", "3").map { it.name }, "a named place's address")
        assertEquals(listOf(null), houses("kirchgasse", "3").map { it.osm })
        assertEquals(listOf("Kirchgasse 7"), houses("kirch", "7").map { it.name })
        assertEquals(listOf(node(33)), houses("kirchgasse", "9").map { it.osm }, "one of several numbers of an element")
        assertEquals("Seldwyla", houses("kirchgasse", "9").single().address)
        assertEquals(listOf(node(35)), houses("hinterwil", "2").map { it.osm }, "a place in the street's stead")
        assertNull(houses("hinterwil", "2").single().address)
    }

    @Test
    fun aNumberIsFoundAsItIsTyped() {
        // "12 A" in OpenStreetMap is 12a in the file; typed either way.
        assertEquals(listOf(node(31)), houses("bahnhofstrasse", "12a").map { it.osm })
        // Typed apart, "12 a" is 12a first; it is also number 12 in a district that starts with "a".
        assertEquals(node(31), houses("bahnhofstrasse", "12", "a").first().osm)
        assertEquals(listOf("Bahnhofstrasse 12a", "Bahnhofstrasse 12"), houses("bahnhofstrasse", "12", "a").map { it.name })
        // A dot or a dash in a number is typed, and read by search, as a break between two words.
        assertEquals(listOf("Kirchgasse 11.1"), houses("kirchgasse", "11", "1").map { it.name })
        assertEquals(listOf("Kirchgasse 4-6"), houses("kirchgasse", "4", "6").map { it.name })
        assertEquals(listOf(node(39)), houses("4", "6", "kirchgasse").map { it.osm })
        assertEquals(emptyList(), houses("kirchgasse", "11"), "a part of a number is not the number")
        assertEquals(emptyList(), houses("kirchgasse", "4"))
        assertEquals(emptyList(), houses("11", "1"), "a number alone names no street")
    }

    /** The houses of "Kirchgasse Hinterwil", a street among thousands ([crowdedSeldwyla]). */
    private fun amongThousands(vararg words: String): List<OfflinePlace> {
        val crowded = RegionSearchFile.open(JdbcSqliteReader(crowdedSeldwyla(File(dir, "crowded.search.db")).toOkioPath()))
        try {
            return crowded.houses(words.toList(), seldwyla.centre, 10).filter { it.house }
        } finally {
            crowded.close()
        }
    }

    @Test
    fun theStreetNamedByEveryTypedWordIsReadAlsoAmongThousands() {
        // 152 streets have the word "kirchgasse" and thousands "hinterwil", which is too many to look
        // up: the one street with both is read, though 150 others come before it in the file.
        assertEquals(listOf("Kirchgasse Hinterwil 41"), amongThousands("kirchgasse", "hinterwil", "41").map { it.name })
        assertEquals(listOf(node(500)), amongThousands("41", "hinterwil", "kirchgasse").map { it.osm })
        // The street of the one word alone is still found among them.
        assertEquals(listOf(way(130)), amongThousands("kirchgasse", "5").map { it.osm })
    }

    @Test
    fun aStreetTypedInPartIsReadBesideATownHundredsOfStreetsAreNamedAfter() {
        // 152 streets have the whole word "hinterwil", the hamlet the house lies in; the street is typed in part.
        val crowded = RegionSearchFile.open(JdbcSqliteReader(crowdedSeldwyla(File(dir, "town.search.db"), hinterwil = 150).toOkioPath()))
        try {
            assertEquals(
                listOf(node(34)),
                crowded
                    .houses(listOf("bahnhofstr", "12", "hinterwil"), seldwyla.centre, 10)
                    .filter {
                        it.house
                    }.map { it.osm },
            )
            // A short word that starts another typed word ("b. Bern") does not count the town's streets twice.
            assertEquals(
                listOf(node(34)),
                crowded.houses(listOf("bahnhofstr", "12", "h", "hinterwil"), seldwyla.centre, 10).filter { it.house }.map { it.osm },
            )
        } finally {
            crowded.close()
        }
    }

    @Test
    fun aNumberWithADotIsNotTheNumberWithoutIt() {
        // 4.1 is typed as "4 1": it is not house 41, and 41 is not 4.1.
        assertEquals(listOf(node(501)), amongThousands("kirchgasse", "hinterwil", "4", "1").map { it.osm })
        assertEquals(listOf(node(500)), amongThousands("kirchgasse", "hinterwil", "41").map { it.osm })
        // 1.1 is typed as the same word twice.
        assertEquals(listOf("Kirchgasse Hinterwil 1.1"), amongThousands("kirchgasse", "hinterwil", "1", "1").map { it.name })
        assertEquals(listOf(node(503)), amongThousands("kirchgasse", "hinterwil", "1").map { it.osm })
        // "12 bis" and "12 ter" are typed as two words and kept as one in the file.
        assertEquals(listOf(node(504)), amongThousands("kirchgasse", "hinterwil", "12", "bis").map { it.osm })
        assertEquals(listOf(node(504)), amongThousands("12bis", "kirchgasse", "hinterwil").map { it.osm })
        assertEquals(emptyList(), amongThousands("kirchgasse", "hinterwil", "12"), "12 is not 12bis")
        assertEquals("12a", RegionSearchFile.joined("12 a"))
        assertEquals("12a", RegionSearchFile.joined("12a"))
        assertEquals("4 1", RegionSearchFile.joined("4 1"))
        assertEquals("11 1a", RegionSearchFile.joined("11 1 a"))
    }

    @Test
    fun twoHousesOfOneNumberThatAreNoElementsAreBothListed() {
        val found = amongThousands("kirchgasse", "hinterwil", "9")
        assertEquals(List(3) { "Kirchgasse Hinterwil 9" }, found.map { it.name })
        assertEquals(listOf(null, null, null), found.map { it.osm })
        // The one 70 m from the first, with the same street, number and town, is the same address and
        // listed once; the one 320 m from it is another, as is the one 2 km away.
        assertEquals(
            listOf(GeoPoint(47.0034, 8.003), GeoPoint(47.00628, 8.003), GeoPoint(47.0034, 8.03)),
            found.map { it.point },
            "the nearest first",
        )
    }

    @Test
    fun aNumberBeforeAStreetWithANumberInItsNameAndAPostcode() {
        // "12 Bahnhofstrasse 8998 Unterwil" has two words that may be the number; so has a street named after a date.
        assertEquals(listOf(node(34)), houses("12", "bahnhofstrasse", "8998", "unterwil").map { it.osm })
        assertEquals(listOf(node(34)), houses("12", "bahnhofstrasse", "8998", "unterwil", "8998").map { it.osm }, "three such words")
    }

    @Test
    fun whatNamesNoHouseFindsNone() {
        assertEquals(emptyList(), houses("bahnhofstrasse"))
        assertEquals(emptyList(), houses("12"))
        assertEquals(emptyList(), houses("bahnhofstrasse", "99"))
        assertEquals(emptyList(), houses("unterwil", "12"), "a town is no street")
        assertEquals(emptyList(), houses("xyzzy", "12"))
        assertEquals(emptyList(), houses("bahnhofstrasse", "1"), "a number is not completed: 1 is not 10 or 12")
    }

    @Test
    fun theDetailsOfAnElement() {
        assertEquals(
            mapOf(
                "opening_hours" to "Mo-Fr 07:00-18:30; Sa 08:00-16:00",
                "phone" to "+41 44 000 00 01",
                "website" to "https://stuebli.example",
                "wheelchair" to "yes",
                "cuisine" to "coffee_shop;cake",
                "level" to "0",
                "payment:lightning" to "yes",
            ),
            file.detailsOf(node(10)),
        )
        assertEquals("+41 44 000 00 02", file.detailsOf(way(100))?.get("contact:phone"))
        assertEquals("info@museum.example", file.detailsOf(OsmId(OsmType.Relation, 200))?.get("email"))
        assertEquals(mapOf("website" to "https://name.example"), file.detailsOf(node(12)), "a named element that is no place")
        assertNull(file.detailsOf(node(19)), "a place without any")
        assertNull(file.detailsOf(way(10)), "another element with the id")
        assertNull(file.detailsOf(node(999)))
    }

    @Test
    fun wheelchairPlacesInABoxReadFromDetailsAndSkipOutside() {
        val found = file.wheelchairIn(seldwyla.view!!).associateBy { it.osm }
        assertEquals(
            setOf(node(10), way(100), OsmId(OsmType.Relation, 200)),
            found.keys,
        )
        assertEquals(Wheelchair.Yes, found[node(10)]?.access)
        assertEquals("Café Zürcher Stübli", found[node(10)]?.name)
        assertEquals(Wheelchair.Limited, found[way(100)]?.access)
        assertEquals("Gasthaus Krone", found[way(100)]?.name)
        assertEquals(Wheelchair.Yes, found[OsmId(OsmType.Relation, 200)]?.access)
        assertEquals(emptyList(), file.wheelchairIn(GeoBox(west = 8.07, south = 47.0, east = 8.09, north = 47.01)))
    }

    @Test
    fun aBoxWithAnEdgeThatIsNotANumberHoldsNoPlaces() {
        val view = seldwyla.view!!
        val boxes =
            listOf(
                view.copy(west = Double.NaN),
                view.copy(east = Double.NaN),
                view.copy(south = Double.NaN),
                view.copy(north = Double.NaN),
            )
        for (box in boxes) {
            assertEquals(0L, file.countIn(box), "countIn $box")
            assertEquals(emptyList(), file.wheelchairIn(box), "wheelchairIn $box")
            assertEquals(emptyList(), file.bitcoinIn(box), "bitcoinIn $box")
        }
    }

    @Test
    fun wheelchairInBoxFiltersNonPlaceKindsAndKeepsSouthWestEdgesOnly() {
        val dbPath = File(dir, "edges-kinds.search.db")
        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE details (osm_id INTEGER NOT NULL, osm_type INTEGER NOT NULL, facts TEXT NOT NULL, " +
                        "PRIMARY KEY (osm_id, osm_type)) WITHOUT ROWID",
                    "INSERT INTO meta VALUES ('west','80000000'),('south','470000000'),('east','80200000'),('north','470200000')",
                    "INSERT INTO kind VALUES (1,'highway','bus_stop',0,1),(2,'highway','elevator',0,1)," +
                        "(3,'highway','footway',1,1),(4,'railway','platform',0,1),(5,'public_transport','stop_position',0,1)," +
                        "(6,'route','bus',0,1),(7,'amenity','cafe',0,1)",
                    "INSERT INTO cell VALUES (897862000, 1, 9)",
                    // South/west inclusive (node 1), north/east exclusive (nodes 8, 9), plus kind filters.
                    "INSERT INTO place VALUES " +
                        "(1,'SW Stop',NULL,0,1,1,470000000,80000000,NULL,NULL,NULL,NULL)," +
                        "(2,'Lift',NULL,0,2,2,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(3,'Path',NULL,1,3,3,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(4,'Plat',NULL,1,4,4,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(5,'StopPos',NULL,0,5,5,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(6,'BusRoute',NULL,2,6,6,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(7,'Café',NULL,0,7,7,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(8,'NorthEdge',NULL,0,8,7,470050000,80010000,NULL,NULL,NULL,NULL)," +
                        "(9,'EastEdge',NULL,0,9,7,470010000,80050000,NULL,NULL,NULL,NULL)",
                    "INSERT INTO details VALUES " +
                        "(1,0,'{\"wheelchair\":\"yes\"}'),(2,0,'{\"wheelchair\":\"yes\"}'),(3,1,'{\"wheelchair\":\"no\"}')," +
                        "(4,1,'{\"wheelchair\":\"yes\"}'),(5,0,'{\"wheelchair\":\"yes\"}'),(6,2,'{\"wheelchair\":\"yes\"}')," +
                        "(7,0,'{\"wheelchair\":\"limited\"}'),(8,0,'{\"wheelchair\":\"yes\"}'),(9,0,'{\"wheelchair\":\"yes\"}')",
                ).forEach(st::execute)
            }
        }
        val custom = RegionSearchFile.open(JdbcSqliteReader(dbPath.toOkioPath()))
        try {
            val found = custom.wheelchairIn(GeoBox(west = 8.0, south = 47.0, east = 8.005, north = 47.005)).associateBy { it.osm }
            assertEquals(setOf(node(1), node(2), node(7)), found.keys)
            assertEquals(Wheelchair.Yes, found[node(1)]?.access)
            assertEquals(Wheelchair.Yes, found[node(2)]?.access)
            assertEquals(Wheelchair.Limited, found[node(7)]?.access)
        } finally {
            custom.close()
        }
    }

    @Test
    fun bitcoinPlacesInABoxReadFromDetailsAndSkipOutside() {
        val found = file.bitcoinIn(seldwyla.view!!).associateBy { it.osmId }
        assertEquals(setOf(node(10)), found.keys)
        assertEquals("Café Zürcher Stübli", found[node(10)]?.name)
        assertEquals(emptyList(), file.bitcoinIn(GeoBox(west = 8.07, south = 47.0, east = 8.09, north = 47.01)))
    }

    @Test
    fun bitcoinInBoxFiltersLinesAndKeepsSouthWestEdgesOnly() {
        val dbPath = File(dir, "bitcoin-edges.search.db")
        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE details (osm_id INTEGER NOT NULL, osm_type INTEGER NOT NULL, facts TEXT NOT NULL, " +
                        "PRIMARY KEY (osm_id, osm_type)) WITHOUT ROWID",
                    "INSERT INTO meta VALUES ('west','80000000'),('south','470000000'),('east','80200000'),('north','470200000')",
                    "INSERT INTO kind VALUES (1,'amenity','cafe',0,1),(2,'highway','residential',1,1),(3,'route','bus',0,1)",
                    "INSERT INTO cell VALUES (897862000, 1, 8)",
                    "INSERT INTO place VALUES " +
                        "(1,'XBT Café',NULL,0,1,1,470000000,80000000,NULL,NULL,NULL,NULL)," +
                        "(2,'Lightning Bar',NULL,0,2,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(3,'Tap Shop',NULL,1,3,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(4,'Onchain Inn',NULL,2,4,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(5,'Street',NULL,1,5,2,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(6,'BusRoute',NULL,2,6,3,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(7,'NorthEdge',NULL,0,7,1,470050000,80010000,NULL,NULL,NULL,NULL)," +
                        "(8,'EastEdge',NULL,0,8,1,470010000,80050000,NULL,NULL,NULL,NULL)",
                    "INSERT INTO details VALUES " +
                        "(1,0,'{\"currency:XBT\":\"yes\"}'),(2,0,'{\"payment:lightning\":\"yes\"}')," +
                        "(3,1,'{\"payment:lightning_contactless\":\"yes\"}'),(4,2,'{\"payment:onchain\":\"yes\"}')," +
                        "(5,1,'{\"currency:XBT\":\"yes\"}'),(6,2,'{\"payment:lightning\":\"yes\"}')," +
                        "(7,0,'{\"currency:XBT\":\"yes\"}'),(8,0,'{\"currency:XBT\":\"yes\"}')",
                ).forEach(st::execute)
            }
        }
        val custom = RegionSearchFile.open(JdbcSqliteReader(dbPath.toOkioPath()))
        try {
            val found = custom.bitcoinIn(GeoBox(west = 8.0, south = 47.0, east = 8.005, north = 47.005)).associateBy { it.osmId }
            assertEquals(setOf(node(1), node(2), way(3), OsmId(OsmType.Relation, 4)), found.keys)
        } finally {
            custom.close()
        }
    }

    @Test
    fun veganInBoxFiltersNonPlaceKindsAndKeepsSouthWestEdgesOnly() {
        val dbPath = File(dir, "vegan-edges.search.db")
        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT NOT NULL PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE details (osm_id INTEGER NOT NULL, osm_type INTEGER NOT NULL, facts TEXT NOT NULL, " +
                        "PRIMARY KEY (osm_id, osm_type)) WITHOUT ROWID",
                    "INSERT INTO meta VALUES ('west','80000000'),('south','470000000'),('east','80200000'),('north','470200000')",
                    "INSERT INTO kind VALUES (1,'amenity','restaurant',0,1),(2,'highway','footway',1,1)",
                    "INSERT INTO cell VALUES (897862000, 1, 7)",
                    "INSERT INTO place VALUES " +
                        "(1,'Roots',NULL,0,1,1,470000000,80000000,NULL,NULL,NULL,NULL)," +
                        "(2,'Hiltl',NULL,0,2,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(3,'Limited Café',NULL,1,3,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(4,'Steakhouse',NULL,0,4,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(5,'Footpath',NULL,1,5,2,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(6,'NorthEdge',NULL,0,6,1,470050000,80010000,NULL,NULL,NULL,NULL)," +
                        "(7,'EastEdge',NULL,0,7,1,470010000,80050000,NULL,NULL,NULL,NULL)",
                    "INSERT INTO details VALUES " +
                        "(1,0,'{\"diet:vegan\":\"only\"}'),(2,0,'{\"diet:vegan\":\"yes\"}')," +
                        "(3,1,'{\"diet:vegan\":\"limited\"}'),(4,0,'{\"diet:vegan\":\"no\"}')," +
                        "(5,1,'{\"diet:vegan\":\"yes\"}'),(6,0,'{\"diet:vegan\":\"yes\"}'),(7,0,'{\"diet:vegan\":\"yes\"}')",
                ).forEach(st::execute)
            }
        }
        val custom = RegionSearchFile.open(JdbcSqliteReader(dbPath.toOkioPath()))
        try {
            val found = custom.veganIn(GeoBox(west = 8.0, south = 47.0, east = 8.005, north = 47.005)).associateBy { it.osm }
            assertEquals(setOf(node(1), node(2), way(3)), found.keys)
            assertEquals(Vegan.Only, found[node(1)]?.vegan)
            assertEquals(Vegan.Yes, found[node(2)]?.vegan)
            assertEquals(Vegan.Limited, found[way(3)]?.vegan)
        } finally {
            custom.close()
        }
    }

    @Test
    fun timedLayerQueriesEmitNullDecisionForQualifyingDetailsWithoutTag() {
        val box = seldwyla.view!!
        val wheelchair = file.timedWheelchairIn(box, 1_000L).associateBy { it.osm }
        assertEquals(Wheelchair.Yes, wheelchair[node(10)]?.place?.access)
        assertTrue(node(13) in wheelchair && wheelchair[node(13)]?.place == null)
        assertNull(wheelchair[node(14)], "places with no details row emit no decision")
        assertNull(wheelchair[way(111)], "streets are skipped")

        val bitcoin = file.timedBitcoinIn(box, 1_000L).associateBy { it.osm }
        assertEquals("Café Zürcher Stübli", bitcoin[node(10)]?.place?.name)
        assertTrue(way(100) in bitcoin && bitcoin[way(100)]?.place == null)
        assertNull(bitcoin[node(14)])

        val vegan = file.timedVeganIn(box, 1_000L).associateBy { it.osm }
        assertTrue(node(10) in vegan && vegan[node(10)]?.place == null)
        assertTrue(node(13) in vegan && vegan[node(13)]?.place == null)
        assertNull(vegan[node(14)])
        assertNull(vegan[way(111)])
    }

    @Test
    fun theDistrictAndTownOfAPoint() {
        assertEquals("Altstadt, Seldwyla", file.localityOf(GeoPoint(47.0013, 8.0011), "Some pin")?.name)
        assertEquals("Altstadt, Seldwyla", file.localityOf(GeoPoint(47.0013, 8.0011), null)?.name)
        assertEquals("Hinterwil, Unterwil", file.localityOf(GeoPoint(47.0002, 8.0801), null)?.name)
        val town = file.localityOf(GeoPoint(47.0, 8.0), "Seldwyla")
        assertTrue(town != null && town.name == null, "the town's own page: the region answers, with no district and town")
        assertEquals("Seldwyla", file.localityOf(GeoPoint(47.001, 8.001), "Altstadt")?.name, "a district's page names its town")
        assertNull(file.localityOf(GeoPoint(47.035, 8.07), null), "no place of the region within 500 m: outside its data")
        // The old town's places lie in the same cell of the grid, the nearest 600 m away.
        assertNull(file.localityOf(GeoPoint(47.0050, 8.0115), null), "places in the grid's cell, none within 500 m")
        assertNull(file.localityOf(GeoPoint(46.0, 7.0), null), "far outside the region")
        assertTrue(file.covers(GeoPoint(47.0, 8.0)))
        assertTrue(!file.covers(GeoPoint(46.0, 7.0)))
    }

    @Test
    fun theFilesWordsAreTheAppsWords() {
        // What the pipeline stored for each place is what the app's own folding makes of its names.
        val stored =
            reader.query(
                "SELECT p.name, p.alt, " +
                    "(SELECT group_concat(t.word, ' ') FROM place_word w JOIN term t ON t.id = w.term WHERE w.place = p.id) FROM place p",
            ) { Triple(it.text(0).orEmpty(), it.text(1), it.text(2).orEmpty()) }
        assertEquals(25, stored.size)
        for ((name, alt, words) in stored) {
            val place = OfflinePlace(name, null, "amenity", "cafe", null, GeoPoint(0.0, 0.0), otherWords = alt)
            assertEquals(wordsOf(place), words.split(' ').toSet(), name)
        }
    }

    @Test
    fun theFilesDistrictsAndTownsAreTheApps() {
        data class Stored(
            val place: OfflinePlace,
            val locality: String?,
        )
        val stored =
            reader.query(
                "SELECT p.name, k.tag_key, k.tag_value, p.lat, p.lon, l.name FROM place p JOIN kind k ON k.id = p.kind " +
                    "LEFT JOIN locality l ON l.id = p.locality",
            ) { row ->
                val point = GeoPoint((row.long(3) ?: 0) / 1e7, (row.long(4) ?: 0) / 1e7)
                Stored(OfflinePlace(row.text(0).orEmpty(), null, row.text(1).orEmpty(), row.text(2).orEmpty(), null, point), row.text(5))
            }
        val localities = Localities(stored.map { it.place }.filter { it.key == "place" })
        for (row in stored) assertEquals(localities.of(row.place), row.locality, row.place.name)
        assertTrue(stored.count { it.locality != null } >= 18)
    }

    @Test
    fun anotherFileOrAnotherFormatIsRefusedAndClosed() {
        fun fileWith(vararg statements: String): JdbcSqliteReader {
            val path = File(dir, "other-${statements.size}-${statements.hashCode()}.db")
            DriverManager.getConnection("jdbc:sqlite:${path.path}").use { db ->
                db.createStatement().use { statement -> statements.forEach(statement::execute) }
            }
            return JdbcSqliteReader(path.toOkioPath())
        }
        val notOurs = fileWith("CREATE TABLE meta (key TEXT, value TEXT)")
        assertFailsWith<RegionSearchFormatException> { RegionSearchFile.open(notOurs) }
        assertTrue(notOurs.closed)

        val newer =
            fileWith(
                "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                "PRAGMA user_version = 2",
                "CREATE TABLE meta (key TEXT, value TEXT)",
            )
        assertEquals(
            "The search file has format 2, not 1",
            assertFailsWith<RegionSearchFormatException> { RegionSearchFile.open(newer) }.message,
        )
        assertTrue(newer.closed)

        val empty = fileWith("PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}", "PRAGMA user_version = 1")
        assertFailsWith<RegionSearchFormatException> { RegionSearchFile.open(empty) }
        assertTrue(empty.closed)

        val noBox =
            fileWith(
                "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                "PRAGMA user_version = 1",
                "CREATE TABLE meta (key TEXT, value TEXT)",
                "CREATE TABLE kind (id INTEGER, tag_key TEXT, tag_value TEXT, line INTEGER, places INTEGER)",
            )
        assertEquals("The search file names no west", assertFailsWith<RegionSearchFormatException> { RegionSearchFile.open(noBox) }.message)
    }

    @Test
    fun aSearchAsksTheFileAFewTimesOnly() {
        val before = reader.queries
        search("cafe seldwyla")
        val asked = reader.queries - before
        assertTrue(asked in 1..60, "a search ran $asked statements")
    }

    @Test
    fun placesByTagsFindsCategoryInViewRegardlessOfLanguage() {
        val restaurants = file.placesByTags(listOf(OsmTag("amenity", "restaurant")), seldwyla)
        assertTrue(restaurants.any { it.name == "Gasthaus Krone" }, restaurants.toString())
        val cafes = file.placesByTags(listOf(OsmTag("amenity", "cafe")), seldwyla)
        assertEquals(listOf(node(10), node(19)), cafes.map { it.osm })
    }

    @Test
    fun timedMotorhomeInAndPlacesByTagsWithRequiredFactsReadRegionFile() {
        val dbPath = File(dir, "motorhome-lpg.search.db")
        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE details (osm_id INTEGER NOT NULL, osm_type INTEGER NOT NULL, facts TEXT NOT NULL, " +
                        "PRIMARY KEY (osm_id, osm_type)) WITHOUT ROWID",
                    "INSERT INTO meta VALUES ('west','80000000'),('south','470000000'),('east','80200000'),('north','470200000')",
                    "INSERT INTO kind VALUES " +
                        "(1,'tourism','caravan_site',0,1)," +
                        "(2,'amenity','sanitary_dump_station',0,1)," +
                        "(3,'amenity','fuel',0,2)," +
                        "(4,'amenity','water_point',0,3)",
                    "INSERT INTO cell VALUES (897862000, 1, 7)",
                    "INSERT INTO place VALUES " +
                        "(1,'Stellplatz Limmat',NULL,0,1,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(2,'Dump Stop',NULL,0,2,2,470020000,80020000,NULL,NULL,NULL,NULL)," +
                        "(3,'Aral LPG',NULL,0,3,3,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(4,'Shell Petrol',NULL,0,4,3,470015000,80015000,NULL,NULL,NULL,NULL)," +
                        "(5,'Public Tap',NULL,0,5,4,470040000,80040000,NULL,NULL,NULL,NULL)," +
                        "(6,'Motorhome Tap',NULL,0,6,4,470042000,80042000,NULL,NULL,NULL,NULL)," +
                        "(7,'Site Tap',NULL,0,7,4,470012000,80012000,NULL,NULL,NULL,NULL)",
                    "INSERT INTO details VALUES " +
                        "(1,0,'{\"power_supply\":\"cee_blue\",\"fee\":\"no\"}')," +
                        "(3,0,'{\"fuel:lpg\":\"yes\",\"fuel:diesel\":\"yes\"}')," +
                        "(4,0,'{\"fuel:diesel\":\"yes\"}')," +
                        "(6,0,'{\"motorhome\":\"yes\"}')",
                ).forEach(st::execute)
            }
        }
        val custom = RegionSearchFile.open(JdbcSqliteReader(dbPath.toOkioPath()))
        try {
            val box = GeoBox(west = 8.0, south = 47.0, east = 8.005, north = 47.005)
            val motorhomes = custom.timedMotorhomeIn(box, 1_000L).associateBy { it.osm }
            assertEquals(MotorhomeKind.CaravanSite, motorhomes[node(1)]?.place?.kind)
            assertEquals("cee_blue", motorhomes[node(1)]?.place?.facts?.get("power_supply"))
            assertEquals(MotorhomeKind.DumpStation, motorhomes[node(2)]?.place?.kind, "dump station without details row stays visible")
            assertNull(motorhomes[node(5)]?.place, "public untagged water point far from any site must be excluded")
            assertEquals(MotorhomeKind.WaterPoint, motorhomes[node(6)]?.place?.kind, "vehicle-tagged water point kept")
            assertEquals(MotorhomeKind.WaterPoint, motorhomes[node(7)]?.place?.kind, "water point within 100 m of site kept")

            assertTrue(custom.hasDetailKey("fuel:lpg"))
            assertEquals(false, custom.hasDetailKey("maxlength"))

            val area = SearchArea(GeoPoint(47.001, 8.001), zoom = 15.0, halfDiagonalMeters = 1_500.0, view = box)
            val lpgStations =
                custom.placesByTags(
                    tags = listOf(OsmTag("amenity", "fuel")),
                    area = area,
                    requiredFacts = mapOf("fuel:lpg" to setOf("yes", "only")),
                )
            assertEquals(listOf(node(3)), lpgStations.map { it.osm })
            assertEquals("yes", lpgStations.single().facts["fuel:lpg"])
        } finally {
            custom.close()
        }
    }

    @Test
    fun timedMotorhomeInAdmitsSemicolonTagValuesAndSkipsSubstrings() {
        val dbPath = File(dir, "motorhome-semicolon.search.db")
        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE details (osm_id INTEGER NOT NULL, osm_type INTEGER NOT NULL, facts TEXT NOT NULL, " +
                        "PRIMARY KEY (osm_id, osm_type)) WITHOUT ROWID",
                    "INSERT INTO meta VALUES ('west','80000000'),('south','470000000'),('east','80200000'),('north','470200000')",
                    "INSERT INTO kind VALUES " +
                        "(1,'tourism','camp_site;caravan_site',0,1)," +
                        "(2,'tourism','camp_site; picnic_site',0,1)," +
                        "(3,'amenity','parking;sanitary_dump_station',0,1)," +
                        "(4,'amenity','drinking_water;water_point',0,2)," +
                        "(5,'amenity','water_point;toilets',0,1)," +
                        "(6,'tourism','my_caravan_site',0,1)," +
                        "(7,'amenity','water_point_extra',0,1)," +
                        "(8,'tourism','caravan_site;camp_site',1,1)," +
                        "(9,'tourism','Caravan_Site ; camp_site',0,1)",
                    "INSERT INTO cell VALUES (897862000, 1, 11)",
                    "INSERT INTO place VALUES " +
                        "(1,'東京RVパーク',NULL,0,101,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(2,'Nairobi Camp',NULL,0,102,2,470015000,80015000,NULL,NULL,NULL,NULL)," +
                        "(3,'Parque Camper',NULL,0,103,3,470020000,80020000,NULL,NULL,NULL,NULL)," +
                        "(4,'Site Water',NULL,0,104,4,470012000,80012000,NULL,NULL,NULL,NULL)," +
                        "(5,'Public Water',NULL,0,105,4,470040000,80040000,NULL,NULL,NULL,NULL)," +
                        "(6,'Tagged Water',NULL,0,106,5,470042000,80042000,NULL,NULL,NULL,NULL)," +
                        "(7,'Substring Camp',NULL,0,107,6,470011000,80011000,NULL,NULL,NULL,NULL)," +
                        "(8,'Substring Water',NULL,0,108,7,470043000,80043000,NULL,NULL,NULL,NULL)," +
                        "(9,'Line Camp',NULL,0,109,8,470013000,80013000,NULL,NULL,NULL,NULL)," +
                        "(10,'Mixed Case Site',NULL,0,110,9,470014000,80014000,NULL,NULL,NULL,NULL)," +
                        "(11,'Dump Water',NULL,0,111,4,470022000,80022000,NULL,NULL,NULL,NULL)",
                    "INSERT INTO details VALUES " +
                        "(101,0,'{\"power_supply\":\"cee_blue\",\"fee\":\"no\"}')," +
                        "(106,0,'{\"motorhome\":\"yes\"}')," +
                        "(108,0,'{\"motorhome\":\"yes\"}')",
                ).forEach(st::execute)
            }
        }
        val custom = RegionSearchFile.open(JdbcSqliteReader(dbPath.toOkioPath()))
        try {
            val box = GeoBox(west = 8.0, south = 47.0, east = 8.005, north = 47.005)
            val motorhomes = custom.timedMotorhomeIn(box, 1_000L).associateBy { it.osm }
            assertEquals(MotorhomeKind.CaravanSite, motorhomes[node(101)]?.place?.kind)
            assertEquals("camp_site;caravan_site", motorhomes[node(101)]?.place?.facts?.get("tourism"))
            assertEquals("cee_blue", motorhomes[node(101)]?.place?.facts?.get("power_supply"))
            assertEquals(MotorhomeKind.CampSite, motorhomes[node(102)]?.place?.kind)
            assertEquals(MotorhomeKind.DumpStation, motorhomes[node(103)]?.place?.kind)
            assertEquals(MotorhomeKind.WaterPoint, motorhomes[node(104)]?.place?.kind, "water point within 100 m of semicolon site kept")
            assertNull(motorhomes[node(105)]?.place, "untagged semicolon water point far from any site must be excluded")
            assertEquals(MotorhomeKind.WaterPoint, motorhomes[node(106)]?.place?.kind, "vehicle-tagged semicolon water point kept")
            assertNull(motorhomes[node(107)], "substring-only tag value must not match")
            assertNull(motorhomes[node(108)], "substring-only water point must not match even with motorhome=yes")
            assertNull(motorhomes[node(109)], "line=1 kind must not appear in motorhome pins")
            assertEquals(MotorhomeKind.CaravanSite, motorhomes[node(110)]?.place?.kind)
            assertEquals(MotorhomeKind.WaterPoint, motorhomes[node(111)]?.place?.kind, "water point within 100 m of semicolon dump kept")
        } finally {
            custom.close()
        }
    }

    @Test
    fun placesByTagsAdmitsEachValueOfASemicolonListAndSkipsSubstrings() {
        val dbPath = File(dir, "category-semicolon.search.db")
        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE details (osm_id INTEGER NOT NULL, osm_type INTEGER NOT NULL, facts TEXT NOT NULL, " +
                        "PRIMARY KEY (osm_id, osm_type)) WITHOUT ROWID",
                    "INSERT INTO meta VALUES ('west','80000000'),('south','470000000'),('east','80200000'),('north','470200000')",
                    "INSERT INTO kind VALUES " +
                        "(1,'amenity','cafe',0,1)," +
                        "(2,'amenity','restaurant;cafe',0,1)," +
                        "(3,'amenity','Cafe ; bar',0,1)," +
                        "(4,'amenity','internet_cafe',0,1)," +
                        "(5,'shop','cafe;bakery',0,1)," +
                        "(6,'amenity','fuel;car_wash',0,2)," +
                        "(7,' Amenity ','bakery;cafe',0,1)",
                    "INSERT INTO cell VALUES (897862000, 1, 8)",
                    "INSERT INTO place VALUES " +
                        "(1,'Café Plain',NULL,0,201,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(2,'喫茶 みどり',NULL,0,202,2,470011000,80011000,NULL,NULL,NULL,NULL)," +
                        "(3,'Padaria São Jorge',NULL,0,203,3,470012000,80012000,NULL,NULL,NULL,NULL)," +
                        "(4,'Net Corner',NULL,0,204,4,470013000,80013000,NULL,NULL,NULL,NULL)," +
                        "(5,'Bakery Shop',NULL,0,205,5,470014000,80014000,NULL,NULL,NULL,NULL)," +
                        "(6,'Posto Lava',NULL,0,206,6,470015000,80015000,NULL,NULL,NULL,NULL)," +
                        "(7,'Wash Only',NULL,0,207,6,470016000,80016000,NULL,NULL,NULL,NULL)," +
                        "(8,'Bäckerei Ecke',NULL,0,208,7,470017000,80017000,NULL,NULL,NULL,NULL)",
                    "INSERT INTO details VALUES " +
                        "(206,0,'{\"fuel:lpg\":\"yes\"}')," +
                        "(207,0,'{\"fuel:lpg\":\"no\"}')",
                ).forEach(st::execute)
            }
        }
        val custom = RegionSearchFile.open(JdbcSqliteReader(dbPath.toOkioPath()))
        try {
            val box = GeoBox(west = 8.0, south = 47.0, east = 8.005, north = 47.005)
            val area = SearchArea(GeoPoint(47.001, 8.001), zoom = 15.0, halfDiagonalMeters = 1_500.0, view = box)
            val cafes = custom.placesByTags(listOf(OsmTag("amenity", "cafe")), area)
            assertEquals(setOf(node(201), node(202), node(203), node(208)), cafes.mapNotNull { it.osm }.toSet(), cafes.toString())
            assertEquals("restaurant;cafe", cafes.single { it.osm == node(202) }.value)
            val normalizedKeyCafes = custom.placesByTags(listOf(OsmTag(" AMENITY ", "Cafe")), area)
            assertEquals(setOf(node(201), node(202), node(203), node(208)), normalizedKeyCafes.mapNotNull { it.osm }.toSet())
            val restaurants = custom.placesByTags(listOf(OsmTag("amenity", "restaurant")), area)
            assertEquals(listOf(node(202)), restaurants.map { it.osm })
            val lpg =
                custom.placesByTags(
                    tags = listOf(OsmTag("amenity", "fuel")),
                    area = area,
                    requiredFacts = mapOf("fuel:lpg" to setOf("yes", "only")),
                )
            assertEquals(listOf(node(206)), lpg.map { it.osm })
        } finally {
            custom.close()
        }
    }

    @Test
    fun corruptCoordinatesAndNonPositiveOsmIdsAreSkippedAcrossRegionQueries() {
        val dbPath = File(dir, "corrupt-region.search.db")
        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE term (id INTEGER PRIMARY KEY, word TEXT NOT NULL, places INTEGER NOT NULL, streets INTEGER NOT NULL)",
                    "CREATE TABLE word (term INTEGER NOT NULL, place INTEGER NOT NULL)",
                    "CREATE TABLE place_word (place INTEGER NOT NULL, term INTEGER NOT NULL)",
                    "CREATE TABLE details (osm_id INTEGER NOT NULL, osm_type INTEGER NOT NULL, facts TEXT NOT NULL, " +
                        "PRIMARY KEY (osm_id, osm_type)) WITHOUT ROWID",
                    "INSERT INTO meta VALUES ('west','80000000'),('south','470000000'),('east','80200000'),('north','950000000')",
                    "INSERT INTO kind VALUES (1,'amenity','cafe',0,2),(2,'place','city',0,2),(3,'tourism','caravan_site',0,2)",
                    "INSERT INTO cell VALUES (897862000, 1, 3),(1192763600, 4, 3)",
                    "INSERT INTO term VALUES (1,'cafe',2,0)",
                    "INSERT INTO place VALUES " +
                        "(1,'Valid Cafe',NULL,0,10,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(2,'Seldwyla',NULL,0,12,2,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(3,'Valid Camp',NULL,0,13,3,470015000,80015000,NULL,NULL,NULL,NULL)," +
                        "(4,'Corrupt Cafe',NULL,0,0,1,950000000,80010000,NULL,NULL,NULL,NULL)," +
                        "(5,'Corrupt City',NULL,0,11,2,950000000,80010000,NULL,NULL,NULL,NULL)," +
                        "(6,'Corrupt Camp',NULL,0,0,3,950000000,80015000,NULL,NULL,NULL,NULL)",
                    "INSERT INTO word VALUES (1,1),(1,4)",
                    "INSERT INTO place_word VALUES (1,1),(4,1)",
                    "INSERT INTO details VALUES " +
                        "(10,0,'{\"wheelchair\":\"yes\",\"diet:vegan\":\"only\",\"currency:XBT\":\"yes\"}')," +
                        "(0,0,'{\"wheelchair\":\"yes\",\"diet:vegan\":\"only\",\"currency:XBT\":\"yes\"}')," +
                        "(13,0,'{\"motorhome\":\"yes\"}')",
                ).forEach(st::execute)
            }
        }
        val custom = RegionSearchFile.open(JdbcSqliteReader(dbPath.toOkioPath()))
        try {
            val box = GeoBox(west = 8.0, south = 47.0, east = 8.02, north = 96.0)
            val area = SearchArea(GeoPoint(47.001, 8.001), zoom = 15.0, halfDiagonalMeters = 1_500.0, view = box)
            assertEquals(listOf("Valid Cafe"), WordSearch(custom).search("cafe", area).map { it.name })
            assertEquals(listOf(node(10)), custom.timedWheelchairIn(box, 1_000L).mapNotNull { it.place?.osm })
            assertEquals(listOf(node(10)), custom.timedBitcoinIn(box, 1_000L).mapNotNull { it.place?.osmId })
            assertEquals(listOf(node(10)), custom.timedVeganIn(box, 1_000L).mapNotNull { it.place?.osm })
            assertEquals(listOf(node(13)), custom.timedMotorhomeIn(box, 1_000L).mapNotNull { it.place?.osm })
            assertEquals("Seldwyla", custom.localityOf(GeoPoint(47.001, 8.001), "Valid Cafe")?.name)
        } finally {
            custom.close()
        }
    }

    @Test
    fun placesByTagsAndLocalityWorkAcrossTheAntimeridian() {
        val dbPath = File(dir, "antimeridian.search.db")
        val row = (-167_900_000L + 900_000_000L) / 100_000L
        val westEdgeCol = (-1_799_950_000L + 1_800_000_000L) / 100_000L // [-180.00, -179.99) -> col 0
        val distractorCol = (1_792_000_000L + 1_800_000_000L) / 100_000L // [179.20, 179.21) -> col 35920
        val townCol = (1_799_850_000L + 1_800_000_000L) / 100_000L // [179.98, 179.99) -> col 35998
        val eastEdgeCol = (1_799_950_000L + 1_800_000_000L) / 100_000L // [179.99, 180.00) -> col 35999
        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE term (id INTEGER PRIMARY KEY, word TEXT NOT NULL, places INTEGER NOT NULL, streets INTEGER NOT NULL)",
                    "CREATE TABLE word (term INTEGER NOT NULL, place INTEGER NOT NULL)",
                    "CREATE TABLE place_word (place INTEGER NOT NULL, term INTEGER NOT NULL)",
                    "CREATE TABLE street (id INTEGER PRIMARY KEY, name TEXT NOT NULL)",
                    "CREATE TABLE street_word (street INTEGER NOT NULL, term INTEGER NOT NULL)",
                    "CREATE TABLE area (id INTEGER PRIMARY KEY, name TEXT NOT NULL)",
                    "CREATE TABLE address (id INTEGER PRIMARY KEY, houses BLOB NOT NULL)",
                    "INSERT INTO meta VALUES ('west','-1800000000'),('south','-170000000'),('east','1800000000'),('north','-160000000')",
                    // Mark cafe count > THROUGH_WORDS (5000) so placesByTags uses the box search path.
                    "INSERT INTO kind VALUES (1,'amenity','cafe',0,6000),(2,'place','town',0,1)",
                    "INSERT INTO cell VALUES " +
                        "(${row * 65_536L + westEdgeCol}, 1, 20)," +
                        "(${row * 65_536L + distractorCol}, 21, 35)," +
                        "(${row * 65_536L + townCol}, 56, 1)," +
                        "(${row * 65_536L + eastEdgeCol}, 57, 15)",
                ).forEach(st::execute)
                val inserts = ArrayList<String>()
                var id = 1
                repeat(20) { i ->
                    inserts += "($id,'Dateline Cafe W$i',NULL,0,${100 + id},1,-167900000,-1799950000,NULL,NULL,NULL,NULL)"
                    id++
                }
                repeat(35) { i ->
                    inserts += "($id,'Far Cafe $i',NULL,0,${100 + id},1,-167900000,1792000000,NULL,NULL,NULL,NULL)"
                    id++
                }
                inserts += "($id,'Somosomo',NULL,0,900,2,-167900000,1799850000,NULL,NULL,NULL,NULL)"
                id++
                repeat(15) { i ->
                    inserts += "($id,'Dateline Cafe E$i',NULL,0,${100 + id},1,-167900000,1799950000,NULL,NULL,NULL,NULL)"
                    id++
                }
                st.execute("INSERT INTO place VALUES ${inserts.joinToString(",")}")
                // Street with houses on both 179.2° and -179.995° so houses() must rank the dateline house first from +179.995°.
                st.execute("INSERT INTO term VALUES (1,'coastal',0,1)")
                st.execute("INSERT INTO street VALUES (1,'Coastal Road')")
                st.execute("INSERT INTO street_word VALUES (1,1)")
                st.execute("INSERT INTO area VALUES (1,'Taveuni West'),(2,'Dateline Edge')")

                fun packHouse(
                    number: String,
                    dLat: Long,
                    dLon: Long,
                    osmId: Long,
                    areaId: Long,
                ): ByteArray {
                    val out = ArrayList<Byte>()

                    fun putVarint(v: Long) {
                        var value = v
                        while (true) {
                            val chunk = (value and 0x7fL).toInt()
                            value = value ushr 7
                            if (value == 0L) {
                                out += chunk.toByte()
                                break
                            }
                            out += (chunk or 0x80).toByte()
                        }
                    }

                    val bytes = number.encodeToByteArray()
                    putVarint(bytes.size.toLong())
                    bytes.forEach(out::add)
                    putVarint(dLat)
                    putVarint(dLon)
                    putVarint(osmId * 4L)
                    putVarint(areaId)
                    return out.toByteArray()
                }

                val addrRow = (-167_900_000L + 900_000_000L) / 1_000_000L
                val addrWestCol = (-1_799_950_000L + 1_800_000_000L) / 1_000_000L
                val addrFarCol = (1_792_000_000L + 1_800_000_000L) / 1_000_000L
                db.prepareStatement("INSERT INTO address VALUES (?, ?)").use { ps ->
                    ps.setLong(1, 8_388_608L + addrRow * 4_096L + addrWestCol)
                    ps.setBytes(2, packHouse("1", 100_000L, 50_000L, 801L, 2L))
                    ps.executeUpdate()
                    ps.setLong(1, 8_388_608L + addrRow * 4_096L + addrFarCol)
                    ps.setBytes(2, packHouse("1", 100_000L, 0L, 802L, 1L))
                    ps.executeUpdate()
                }
            }
        }
        val custom = RegionSearchFile.open(JdbcSqliteReader(dbPath.toOkioPath()))
        try {
            val area = SearchArea(GeoPoint(-16.7900, 179.9950), zoom = 14.0, halfDiagonalMeters = 3_000.0)
            val cafes = custom.placesByTags(listOf(OsmTag("amenity", "cafe")), area)
            assertTrue(cafes.any { it.point.lon < 0.0 }, "must find cafes across ±180° via split boxes: $cafes")
            // Pin on -179.995° within 500 m of Dateline Cafe, named by town across ±180° at +179.985°.
            assertEquals("Somosomo", custom.localityOf(GeoPoint(-16.7900, -179.9955), null)?.name)
            // House at -179.995° must rank before far house at 179.2° when searching from +179.995°.
            val houses = custom.houses(listOf("coastal", "1"), area.centre, limit = 2)
            assertEquals(listOf("Dateline Edge", "Taveuni West"), houses.map { it.address })
        } finally {
            custom.close()
        }
    }

    @Test
    fun ofKindsSkipsLabelSortAndReusesExactQueryWhenNoMixedLabelKindsExist() {
        val dbPath = File(dir, "of-kinds-reuse.search.db")
        val townOsmId = 99_999L
        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL) WITHOUT ROWID",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE term (id INTEGER PRIMARY KEY, word TEXT NOT NULL, places INTEGER NOT NULL, streets INTEGER NOT NULL)",
                    "CREATE TABLE word (term INTEGER NOT NULL, place INTEGER NOT NULL)",
                    "CREATE TABLE place_word (place INTEGER NOT NULL, term INTEGER NOT NULL)",
                    "INSERT INTO meta VALUES ('west','80000000'),('south','470000000'),('east','80400000'),('north','470400000')",
                    "INSERT INTO kind VALUES " +
                        "(1,'amenity','cafe',0,450)," +
                        "(2,'place','town',0,1)," +
                        "(3,'amenity','townhall',0,450)," +
                        "(4,'place','village',0,450)",
                    "INSERT INTO term VALUES (1,'cafeteria',1,0)",
                ).forEach(st::execute)
                val inserts = ArrayList<String>()
                var id = 1
                // 449 cafes clustered around (47.001, 8.001) plus 1 farther east/north for centre/view checks.
                repeat(449) { i ->
                    val lat = 470_010_000L + (i % 25) * 100L
                    val lon = 80_010_000L + (i / 25) * 100L
                    inserts += "($id,'Kaffee $i',NULL,0,$id,1,$lat,$lon,NULL,NULL,NULL,NULL)"
                    id++
                }
                val farCafeId = id++
                inserts += "($farCafeId,'Kaffee Fern',NULL,0,$farCafeId,1,470250000,80250000,NULL,NULL,NULL,NULL)"
                val cafeteriaId = id++
                inserts += "($cafeteriaId,'Cafeteria Nord',NULL,0,$cafeteriaId,1,470010050,80010050,NULL,NULL,NULL,NULL)"
                st.execute("INSERT INTO word VALUES (1,$cafeteriaId)")
                // 450 villages (all label kinds) so countFrom("village") > 400.
                repeat(450) { i ->
                    val lat = 470_010_000L + (i % 25) * 100L
                    val lon = 80_010_000L + (i / 25) * 100L
                    inserts += "($id,'Dorf $i',NULL,0,$id,4,$lat,$lon,NULL,NULL,NULL,NULL)"
                    id++
                }
                // 450 townhalls ("Town hall") near (47.001, 8.001) and 1 place=town ("Town") farther away.
                repeat(450) { i ->
                    val lat = 470_010_000L + (i % 25) * 100L
                    val lon = 80_010_000L + (i / 25) * 100L
                    inserts += "($id,'Rathaus $i',NULL,0,$id,3,$lat,$lon,NULL,NULL,NULL,NULL)"
                    id++
                }
                inserts += "($id,'Town',NULL,0,$townOsmId,2,470200000,80200000,NULL,NULL,NULL,NULL)"
                st.execute("INSERT INTO place VALUES ${inserts.joinToString(",")}")
            }
        }
        val sqlLog = ArrayList<String>()
        val inner = JdbcSqliteReader(dbPath.toOkioPath())
        val spy =
            object : SqliteReader {
                override fun <T> query(
                    sql: String,
                    args: List<Any?>,
                    read: (SqliteRow) -> T,
                ): List<T> {
                    sqlLog += sql
                    return inner.query(sql, args, read)
                }

                override fun close() = inner.close()
            }
        val custom = RegionSearchFile.open(spy)
        try {
            val searcher = WordSearch(custom)
            val area1 = SearchArea(GeoPoint(47.001, 8.001), zoom = 15.0, halfDiagonalMeters = 1_500.0)

            // Non-label kinds ("cafe"): exact reuses from's ofKinds answer and drops p.kind IN (...) DESC.
            sqlLog.clear()
            val cafesAt1 = searcher.search("cafe", area1)
            assertEquals(30, cafesAt1.size)
            val cafeKindQueries = sqlLog.filter { it.startsWith("SELECT ") && "FROM place p WHERE p.kind IN (1)" in it }
            assertEquals(1, cafeKindQueries.size, "expected 1 ofKinds query for cafe, got: $cafeKindQueries")
            assertTrue("DESC" !in cafeKindQueries.single(), "non-label ofKinds should drop label sort: ${cafeKindQueries.single()}")

            // Label-only kinds ("village"): exact reuses from's ofKinds answer and drops p.kind IN (...) DESC.
            sqlLog.clear()
            val villages = searcher.search("village", area1)
            assertEquals(30, villages.size)
            val villageKindQueries = sqlLog.filter { it.startsWith("SELECT ") && "FROM place p WHERE p.kind IN (4)" in it }
            assertEquals(1, villageKindQueries.size, "expected 1 ofKinds query for village, got: $villageKindQueries")
            assertTrue("DESC" !in villageKindQueries.single(), "label-only ofKinds should drop label sort: ${villageKindQueries.single()}")

            // Moving the centre must miss the cache and return the café near area2 first.
            sqlLog.clear()
            val area2 = SearchArea(GeoPoint(47.025, 8.025), zoom = 15.0, halfDiagonalMeters = 1_500.0)
            val cafesAt2 = searcher.search("cafe", area2)
            assertEquals("Kaffee Fern", cafesAt2.first().name)
            val cafeQueriesAt2 = sqlLog.filter { it.startsWith("SELECT ") && "FROM place p WHERE p.kind IN (1)" in it }
            assertEquals(1, cafeQueriesAt2.size, "expected 1 ofKinds query at area2, got: $cafeQueriesAt2")

            // A view query must not reuse view=null cache and must find the café inside the view.
            sqlLog.clear()
            val farView = GeoBox(west = 8.024, south = 47.024, east = 8.026, north = 47.026)
            val cafesWithView = searcher.search("cafe", area1.copy(view = farView))
            assertEquals("Kaffee Fern", cafesWithView.first().name)
            assertTrue(sqlLog.any { "FROM place p WHERE p.kind IN (1) AND p.lat BETWEEN" in it })

            // Mixed label + non-label kinds ("town" -> place=town + amenity=townhall): exact MUST still sort labels first.
            sqlLog.clear()
            val towns = searcher.search("town", area1)
            assertEquals(OsmId(OsmType.Node, townOsmId), towns.first().osm)
            assertEquals(OsmId(OsmType.Node, townOsmId), custom.exact("town", area1.centre, 400).first().osm)
            val mixedQueries = sqlLog.filter { it.startsWith("SELECT ") && "FROM place p WHERE p.kind IN (2,3)" in it }
            assertEquals(2, mixedQueries.size, "mixed label/non-label kinds must not reuse unsorted from() answer: $mixedQueries")
            assertTrue("DESC" !in mixedQueries[0], "from() should not sort labels first: ${mixedQueries[0]}")
            assertTrue("p.kind IN (2,4) DESC" in mixedQueries[1], "exact() must keep label sort: ${mixedQueries[1]}")
        } finally {
            custom.close()
        }
    }

    @Test
    fun housesMatchUmlautsTypedAsAeOeUeAndFollowTheSpellingRules() {
        val dbPath = File(dir, "umlaut-houses.search.db")
        val addrRow = (470_000_000L + 900_000_000L) / 1_000_000L
        val addrCol = (80_000_000L + 1_800_000_000L) / 1_000_000L
        val cellId = 8_388_608L + addrRow * 4_096L + addrCol

        fun packHouses(entries: List<Pair<String, Pair<Long, Pair<Long, Long>>>>): ByteArray {
            val out = java.io.ByteArrayOutputStream()

            fun putVarint(v: Long) {
                var value = v
                while (true) {
                    val chunk = (value and 0x7fL).toInt()
                    value = value ushr 7
                    if (value == 0L) {
                        out.write(chunk)
                        break
                    }
                    out.write(chunk or 0x80)
                }
            }
            for ((number, payload) in entries) {
                val (dLat, rest) = payload
                val (dLon, osmAndArea) = rest
                val osmId = osmAndArea ushr 16
                val areaId = osmAndArea and 0xffffL
                val bytes = number.encodeToByteArray()
                putVarint(bytes.size.toLong())
                out.write(bytes)
                putVarint(dLat)
                putVarint(dLon)
                putVarint(osmId * 4L)
                putVarint(areaId)
            }
            return out.toByteArray()
        }

        DriverManager.getConnection("jdbc:sqlite:${dbPath.path}").use { db ->
            db.autoCommit = false
            db.createStatement().use { st ->
                listOf(
                    "PRAGMA application_id = ${RegionSearchFile.APPLICATION_ID}",
                    "PRAGMA user_version = ${RegionSearchFile.FORMAT}",
                    "CREATE TABLE meta (key TEXT PRIMARY KEY, value TEXT NOT NULL)",
                    "CREATE TABLE kind (id INTEGER PRIMARY KEY, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, " +
                        "line INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE cell (id INTEGER PRIMARY KEY, first INTEGER NOT NULL, places INTEGER NOT NULL)",
                    "CREATE TABLE place (id INTEGER PRIMARY KEY, name TEXT NOT NULL, alt TEXT, osm_type INTEGER NOT NULL, " +
                        "osm_id INTEGER NOT NULL, kind INTEGER NOT NULL, lat INTEGER NOT NULL, lon INTEGER NOT NULL, " +
                        "locality INTEGER, street INTEGER, number TEXT, area INTEGER)",
                    "CREATE TABLE term (id INTEGER PRIMARY KEY, word TEXT NOT NULL, places INTEGER NOT NULL, streets INTEGER NOT NULL)",
                    "CREATE TABLE word (term INTEGER NOT NULL, place INTEGER NOT NULL)",
                    "CREATE TABLE place_word (place INTEGER NOT NULL, term INTEGER NOT NULL)",
                    "CREATE TABLE prefix (prefix TEXT PRIMARY KEY, places INTEGER NOT NULL)",
                    "CREATE TABLE street (id INTEGER PRIMARY KEY, name TEXT NOT NULL)",
                    "CREATE TABLE street_word (term INTEGER NOT NULL, street INTEGER NOT NULL, PRIMARY KEY (term, street)) WITHOUT ROWID",
                    "CREATE TABLE locality (id INTEGER PRIMARY KEY, name TEXT NOT NULL)",
                    "CREATE TABLE area (id INTEGER PRIMARY KEY, name TEXT NOT NULL)",
                    "CREATE TABLE address (id INTEGER PRIMARY KEY, houses BLOB NOT NULL)",
                    "INSERT INTO meta VALUES ('west','80000000'),('south','470000000'),('east','81000000'),('north','471000000')",
                    "INSERT INTO kind VALUES " +
                        "(1,'place','city',0,4),(2,'place','suburb',0,1),(3,'amenity','cafe',0,1),(4,'highway','residential',1,1)",
                    "INSERT INTO cell VALUES (" +
                        "${(470_000_000L + 900_000_000L) / 100_000L * 65_536L + (80_000_000L + 1_800_000_000L) / 100_000L}, 1, 7)",
                    "INSERT INTO locality VALUES (1,'Zürich')",
                    // Places: Zürich city (47.001, 8.001), Altstadt suburb (47.002, 8.002), Blumenau (47.030, 8.030),
                    // Muellerdorf (47.040, 8.040), Rüti (47.050, 8.050), Mühlecafé at Mühlestrasse 5, highway Mühlestrasse.
                    "INSERT INTO place VALUES " +
                        "(1,'Zürich',NULL,0,1,1,470010000,80010000,NULL,NULL,NULL,NULL)," +
                        "(2,'Altstadt',NULL,0,2,2,470020000,80020000,1,NULL,NULL,NULL)," +
                        "(3,'Blumenau',NULL,0,3,1,470300000,80300000,NULL,NULL,NULL,NULL)," +
                        "(4,'Muellerdorf',NULL,0,4,1,470400000,80400000,NULL,NULL,NULL,NULL)," +
                        "(5,'Rüti',NULL,0,5,1,470500000,80500000,NULL,NULL,NULL,NULL)," +
                        "(6,'Mühlecafé',NULL,0,6,3,470010000,80010000,1,1,'5',1)," +
                        "(7,'Mühlestrasse',NULL,1,7,4,470010000,80010000,1,NULL,NULL,NULL)",
                    "INSERT INTO area VALUES " +
                        "(1,'8001 Zürich'),(2,'8002 Blumenau'),(3,'8003 Muellerdorf'),(4,'2000 Rüti')," +
                        "(5,'8004 Küsnacht'),(6,'8005 Feürstadt'),(7,'8006 Qüllen'),(8,'8007 Bühl'),(9,'3000 Bern'),(10,'9320 Arbon'),(11,'6000 Lindental')",
                ).forEach(st::execute)

                val terms =
                    listOf(
                        Triple(1L, "muhlestrasse", 2L),
                        Triple(2L, "zurcher", 2L),
                        Triple(3L, "strasse", 2L),
                        Triple(4L, "sud", 1L),
                        Triple(5L, "blutenweg", 1L),
                        Triple(6L, "blumenweg", 1L),
                        Triple(7L, "rutiweg", 1L),
                        Triple(8L, "feurweg", 1L),
                        Triple(9L, "quellenstrasse", 1L),
                        Triple(10L, "backer", 1L),
                        Triple(11L, "gasse", 1L),
                        Triple(12L, "uberlandstrasse", 1L),
                        Triple(13L, "bahnhofstrasse", 1L),
                        Triple(14L, "muellerweg", 1L),
                        Triple(15L, "mullerweg", 1L),
                        Triple(16L, "backerstrasse", 1L),
                        Triple(17L, "mueller", 1L),
                        Triple(18L, "muller", 2001L),
                        Triple(19L, "kirchgasse", 1L),
                        Triple(20L, "zuerich", 1L),
                        Triple(21L, "zurich", 2010L),
                        Triple(22L, "qullenstrasse", 1L),
                        Triple(24L, "oberwil", 101L),
                        Triple(25L, "zurcherstrasse", 100L),
                        Triple(26L, "goettinger", 100L),
                        Triple(27L, "gottinger", 1L),
                        Triple(28L, "ost", 101L),
                        Triple(29L, "muhle", 1L),
                        Triple(30L, "platz", 1L),
                        // The counts alone decide what is looked up: "linden" as common as 3,000 streets,
                        // "buehl" as typed 4,000, its folded "buhl" 5, "kuehn" as typed 1, its folded "kuhn" 2,500.
                        Triple(31L, "buehl", 4000L),
                        Triple(32L, "buhl", 5L),
                        Triple(33L, "linden", 3000L),
                        Triple(34L, "kuehn", 1L),
                        Triple(35L, "kuhn", 2500L),
                        // "bern" 3,000 streets (101 here), "loewen" as typed 100 (1 here), its folded "lowen" 5,000.
                        Triple(36L, "bern", 3000L),
                        Triple(37L, "loewenweg", 100L),
                        Triple(38L, "lowen", 5000L),
                        // "hueber" as typed 2,500 streets, its folded "huber" 5,000, beside "linden" (3,000).
                        Triple(39L, "hueberweg", 2500L),
                        Triple(40L, "huber", 5000L),
                        // "graeber" as typed 100, its folded "graber" 1,000, beside "arbon" (1,050, 101 here).
                        Triple(41L, "graeberweg", 100L),
                        Triple(42L, "graber", 1000L),
                        Triple(43L, "arbon", 1050L),
                    )
                // The words are numbered in their order, as in a region's file: a prefix's words are one range.
                val termIds = terms.sortedBy { it.second }.mapIndexed { index, term -> term.first to index + 1L }.toMap()
                val termStmt = db.prepareStatement("INSERT INTO term VALUES (?, ?, ?, ?)")
                for ((id, word, streets) in terms) {
                    termStmt.setLong(1, termIds.getValue(id))
                    termStmt.setString(2, word)
                    termStmt.setLong(3, if (id == 1L) 2L else 0L)
                    termStmt.setLong(4, streets)
                    termStmt.executeUpdate()
                }
                termStmt.close()
                val muhlestrasse = termIds.getValue(1L)
                st.execute("INSERT INTO word VALUES ($muhlestrasse,6),($muhlestrasse,7)")
                st.execute("INSERT INTO place_word VALUES (6,$muhlestrasse),(7,$muhlestrasse)")

                val streets =
                    listOf(
                        1L to ("Mühlestrasse" to listOf(1L)),
                        2L to ("Zürcher Strasse" to listOf(2L, 3L)),
                        3L to ("Zürcher Strasse Süd" to listOf(2L, 3L, 4L)),
                        4L to ("Blütenweg" to listOf(5L)),
                        5L to ("Blumenweg" to listOf(6L)),
                        6L to ("Rütiweg" to listOf(7L)),
                        7L to ("Feürweg" to listOf(8L)),
                        8L to ("Quellenstrasse" to listOf(9L)),
                        9L to ("Qüllenstrasse" to listOf(22L)),
                        10L to ("Bäcker-Gasse" to listOf(10L, 11L)),
                        11L to ("Überlandstrasse" to listOf(12L)),
                        12L to ("Bahnhofstrasse" to listOf(13L)),
                        13L to ("Muellerweg" to listOf(14L)),
                        14L to ("Müllerweg" to listOf(15L)),
                        15L to ("Bäckerstrasse" to listOf(16L)),
                        16L to ("Mueller" to listOf(17L)),
                        17L to ("Kirchgasse" to listOf(19L)),
                        18L to ("Zuerichweg" to listOf(20L)),
                        19L to ("Buehl" to listOf(31L)),
                        20L to ("Bühl" to listOf(32L)),
                        21L to ("Linden" to listOf(33L)),
                        22L to ("Kuehn" to listOf(34L)),
                        23L to ("Kühn" to listOf(35L)),
                        24L to ("Loewenweg" to listOf(37L)),
                        25L to ("Hueberweg" to listOf(39L)),
                        26L to ("Graeberweg" to listOf(41L)),
                        // Ranked tests with > MAX_STREETS (100) lower-ID competitors:
                        // - weight: "Mühle Oberwil" (7101) vs 101 "Oberwil <id>" (7000..7100) for "muehle oberwil 5"
                        // - whole: "Zürcher Platz" (8100) vs 100 "Zürcherstrasse <id>" (8000..8099) for "zuercher 5"
                        // - untyped: "Göttinger Ost" (8300) vs 100 "Goettinger Ost <id>" (8200..8299) for "goettinger ost 5"
                        7_101L to ("Mühle Oberwil" to listOf(29L, 24L)),
                        8_100L to ("Zürcher Platz" to listOf(2L, 30L)),
                        8_300L to ("Göttinger Ost" to listOf(27L, 28L)),
                    )
                val streetStmt = db.prepareStatement("INSERT INTO street VALUES (?, ?)")
                val swStmt = db.prepareStatement("INSERT INTO street_word (term, street) VALUES (?, ?)")
                for ((id, info) in streets) {
                    streetStmt.setLong(1, id)
                    streetStmt.setString(2, info.first)
                    streetStmt.executeUpdate()
                    for (t in info.second) {
                        swStmt.setLong(1, termIds.getValue(t))
                        swStmt.setLong(2, id)
                        swStmt.executeUpdate()
                    }
                }
                // 2,001 "Müller <id>" streets (> MAX_STREETS_A_WORD) and 2,001 "Zürich <id>" streets (counted as 2,010).
                for (id in 1_000L..3_000L) {
                    val name = if (id == 1_000L) "Müller" else "Müller $id"
                    streetStmt.setLong(1, id)
                    streetStmt.setString(2, name)
                    streetStmt.executeUpdate()
                    swStmt.setLong(1, termIds.getValue(18L))
                    swStmt.setLong(2, id)
                    swStmt.executeUpdate()
                }
                for (id in 4_000L..6_000L) {
                    streetStmt.setLong(1, id)
                    streetStmt.setString(2, "Zürich $id")
                    streetStmt.executeUpdate()
                    swStmt.setLong(1, termIds.getValue(21L))
                    swStmt.setLong(2, id)
                    swStmt.executeUpdate()
                }
                for (id in 7_000L..7_100L) {
                    streetStmt.setLong(1, id)
                    streetStmt.setString(2, "Oberwil $id")
                    streetStmt.executeUpdate()
                    swStmt.setLong(1, termIds.getValue(24L))
                    swStmt.setLong(2, id)
                    swStmt.executeUpdate()
                }
                for (id in 8_000L..8_099L) {
                    streetStmt.setLong(1, id)
                    streetStmt.setString(2, "Zürcherstrasse $id")
                    streetStmt.executeUpdate()
                    swStmt.setLong(1, termIds.getValue(25L))
                    swStmt.setLong(2, id)
                    swStmt.executeUpdate()
                }
                for (id in 8_200L..8_299L) {
                    streetStmt.setLong(1, id)
                    streetStmt.setString(2, "Goettinger Ost $id")
                    streetStmt.executeUpdate()
                    swStmt.setLong(1, termIds.getValue(26L))
                    swStmt.setLong(2, id)
                    swStmt.executeUpdate()
                    swStmt.setLong(1, termIds.getValue(28L))
                    swStmt.setLong(2, id)
                    swStmt.executeUpdate()
                }
                for (id in 9_000L..9_100L) {
                    streetStmt.setLong(1, id)
                    streetStmt.setString(2, "Bern $id")
                    streetStmt.executeUpdate()
                    swStmt.setLong(1, termIds.getValue(36L))
                    swStmt.setLong(2, id)
                    swStmt.executeUpdate()
                }
                for (id in 9_200L..9_300L) {
                    streetStmt.setLong(1, id)
                    streetStmt.setString(2, "Arbon $id")
                    streetStmt.executeUpdate()
                    swStmt.setLong(1, termIds.getValue(43L))
                    swStmt.setLong(2, id)
                    swStmt.executeUpdate()
                }
                streetStmt.close()
                swStmt.close()

                val addrStmt = db.prepareStatement("INSERT INTO address VALUES (?, ?)")

                fun putAddr(
                    streetId: Long,
                    entries: List<Pair<String, Pair<Long, Pair<Long, Long>>>>,
                ) {
                    addrStmt.setLong(1, streetId * 8_388_608L + addrRow * 4_096L + addrCol)
                    addrStmt.setBytes(2, packHouses(entries))
                    addrStmt.executeUpdate()
                }
                val zurich = 10_000L to 10_000L
                val altstadt = 20_000L to 20_000L
                val blumenau = 300_000L to 300_000L
                val muellerdorf = 400_000L to 400_000L
                val ruti = 500_000L to 500_000L
                putAddr(1L, listOf("5" to (zurich.first to (zurich.second to ((101L shl 16) or 1L)))))
                putAddr(2L, listOf("5" to (zurich.first to (zurich.second to ((102L shl 16) or 1L)))))
                putAddr(3L, listOf("5" to (zurich.first to (zurich.second to ((103L shl 16) or 1L)))))
                putAddr(4L, listOf("5" to (zurich.first to (zurich.second to ((104L shl 16) or 1L)))))
                putAddr(5L, listOf("5" to (zurich.first to (zurich.second to ((105L shl 16) or 1L)))))
                putAddr(6L, listOf("5" to (ruti.first to (ruti.second to ((106L shl 16) or 4L)))))
                putAddr(7L, listOf("5" to (zurich.first to (zurich.second to ((107L shl 16) or 1L)))))
                putAddr(8L, listOf("5" to (zurich.first to (zurich.second to ((108L shl 16) or 1L)))))
                putAddr(9L, listOf("5" to (zurich.first to (zurich.second to ((109L shl 16) or 1L)))))
                putAddr(10L, listOf("5" to (zurich.first to (zurich.second to ((110L shl 16) or 1L)))))
                putAddr(11L, listOf("5" to (zurich.first to (zurich.second to ((111L shl 16) or 1L)))))
                val farOutsideLocalities = 900_000L to 900_000L
                putAddr(
                    12L,
                    listOf(
                        "5" to (zurich.first to (zurich.second to ((112L shl 16) or 1L))),
                        "5" to (blumenau.first to (blumenau.second to ((113L shl 16) or 2L))),
                        "5" to (muellerdorf.first to (muellerdorf.second to ((114L shl 16) or 3L))),
                        "5" to (ruti.first to (ruti.second to ((115L shl 16) or 4L))),
                        "5" to (altstadt.first to (altstadt.second to ((116L shl 16) or 0L))),
                        "5" to (farOutsideLocalities.first to (farOutsideLocalities.second to ((123L shl 16) or 5L))),
                        "5" to (farOutsideLocalities.first to (farOutsideLocalities.second to ((124L shl 16) or 6L))),
                        "5" to (farOutsideLocalities.first to (farOutsideLocalities.second to ((125L shl 16) or 7L))),
                    ),
                )
                // Muellerweg 5 farther than Müllerweg 5 and Müller 5, in "8001 Zürich" all three.
                putAddr(13L, listOf("5" to (blumenau.first to (blumenau.second to ((117L shl 16) or 1L)))))
                putAddr(14L, listOf("5" to (zurich.first to (zurich.second to ((118L shl 16) or 1L)))))
                putAddr(15L, listOf("5" to (muellerdorf.first to (muellerdorf.second to ((119L shl 16) or 3L)))))
                putAddr(16L, listOf("5" to (zurich.first to (zurich.second to ((120L shl 16) or 1L)))))
                putAddr(17L, listOf("5" to (zurich.first to (zurich.second to ((121L shl 16) or 1L)))))
                putAddr(1_000L, listOf("5" to (zurich.first to (zurich.second to ((122L shl 16) or 1L)))))
                putAddr(7_101L, listOf("5" to (zurich.first to (zurich.second to ((126L shl 16) or 1L)))))
                putAddr(8_100L, listOf("5" to (zurich.first to (zurich.second to ((127L shl 16) or 1L)))))
                putAddr(8_300L, listOf("5" to (zurich.first to (zurich.second to ((128L shl 16) or 1L)))))
                putAddr(20L, listOf("5" to (zurich.first to (zurich.second to ((129L shl 16) or 1L)))))
                putAddr(21L, listOf("5" to (farOutsideLocalities.first to (farOutsideLocalities.second to ((130L shl 16) or 8L)))))
                putAddr(22L, listOf("5" to (farOutsideLocalities.first to (farOutsideLocalities.second to ((131L shl 16) or 8L)))))
                putAddr(24L, listOf("5" to (farOutsideLocalities.first to (farOutsideLocalities.second to ((132L shl 16) or 9L)))))
                putAddr(25L, listOf("5" to (farOutsideLocalities.first to (farOutsideLocalities.second to ((133L shl 16) or 11L)))))
                putAddr(26L, listOf("5" to (farOutsideLocalities.first to (farOutsideLocalities.second to ((134L shl 16) or 10L)))))
                addrStmt.close()
                db.commit()
            }
        }

        val customReader = JdbcSqliteReader(dbPath.toOkioPath())
        val custom = RegionSearchFile.open(customReader)
        try {
            val centre = GeoPoint(47.001, 8.001)

            fun found(vararg words: String) = custom.houses(words.toList(), centre, 10).filter { it.house }

            // Street umlaut as ae/oe/ue (whole, prefix, and as typed) plus place at address and street row.
            assertEquals(listOf(node(101)), found("muehlestrasse", "5").map { it.osm })
            assertEquals(setOf(node(101), node(126)), found("muehle", "5").map { it.osm }.toSet())
            assertEquals(listOf(node(101)), found("muhlestrasse", "5").map { it.osm })
            assertEquals(
                listOf("Mühlestrasse 5", "Mühlecafé", "Mühlestrasse"),
                custom.houses(listOf("muehlestrasse", "5"), centre, 10).map { it.name },
            )

            // Both street and town spelled with ae/oe/ue.
            assertEquals(listOf(node(101)), found("muehlestrasse", "5", "zuerich").map { it.osm })
            assertEquals(listOf(node(119)), found("baeckerstrasse", "5", "muellerdorf").map { it.osm })

            // Multi-word street: exact match beats extra untyped word, hyphenated and capital-umlaut streets work.
            assertEquals(listOf(node(102), node(103)), found("zuercher", "strasse", "5").map { it.osm })
            assertEquals(listOf(node(102), node(127), node(103)), found("zuercher", "5").map { it.osm })
            assertEquals(listOf(node(110), node(119)), found("baecker", "5").map { it.osm })
            assertEquals(listOf(node(110)), found("baecker", "gasse", "5").map { it.osm })
            assertEquals(listOf(node(111)), found("ueberlandstrasse", "5").map { it.osm })

            // Literal "ue" and umlaut "ü" are both found, even when the folded form has > 2,000 streets:
            // the streets as typed first (Mueller 5 and Muellerweg 5), then those with the umlaut, even nearer.
            assertEquals(listOf(node(117), node(118)), found("muellerweg", "5").map { it.osm })
            assertEquals(listOf(node(120), node(117), node(122)), found("mueller", "5").map { it.osm })

            // Town/locality/area umlaut filter: "zuerich" matches area "8001 Zürich" and locality "Altstadt, Zürich",
            // "kuesnacht" matches area-only "8004 Küsnacht", and "blue" never matches "Blumenau" or "Blumenweg".
            assertEquals(setOf(node(112), node(116)), found("bahnhofstrasse", "5", "zuerich").map { it.osm }.toSet())
            assertEquals(listOf(node(123)), found("bahnhofstrasse", "5", "kuesnacht").map { it.osm })
            assertEquals(emptyList(), found("bahnhofstrasse", "5", "blue"))
            assertEquals(listOf(node(104)), found("blue", "5").map { it.osm })
            assertEquals(listOf(node(104)), found("bluetenweg", "5").map { it.osm })

            // Short words (< 4 letters) and "ue" after a/e/q never match umlauts (street or area).
            assertEquals(emptyList(), found("rue", "5"))
            assertEquals(emptyList(), found("bahnhofstrasse", "5", "rue"))
            assertEquals(listOf(node(106)), found("ruetiweg", "5", "rueti").map { it.osm })
            assertEquals(emptyList(), found("feuer", "5"))
            assertEquals(emptyList(), found("bahnhofstrasse", "5", "feuer"))
            assertEquals(listOf(node(108)), found("quelle", "5").map { it.osm })
            assertEquals(emptyList(), found("bahnhofstrasse", "5", "quelle"))

            // Ranked weight, whole, and untyped must each use umlaut spelling to lift a higher-ID street into top 100.
            assertEquals(listOf(node(126)), found("muehle", "oberwil", "5").map { it.osm })
            assertTrue(node(127) in found("zuercher", "5").map { it.osm })
            assertEquals(listOf(node(128)), found("goettinger", "ost", "5").map { it.osm })

            // Each reading has its own rarest word: as typed "zuerich" (1) and "mueller" (2) are both read,
            // but Mueller 5 is in "8001 Zürich" only with the umlaut spelled; spelled, "muller" (2,002) is
            // read and "zurich" (2,010) is not, which finds Müller 5. In either order, all three nearest first.
            assertEquals(listOf(node(120), node(122), node(117)), found("mueller", "5", "zuerich").map { it.osm })
            assertEquals(listOf(node(120), node(122), node(117)), found("zuerich", "5", "mueller").map { it.osm })
            // As typed, "kuehn" (1) and "buhl" (5) find Kuehn 5 in Bühl; spelled, "kuhn" (2,500) is not read.
            assertEquals(listOf(node(131)), found("kuehn", "5", "buhl").map { it.osm })
            // As typed, "linden" (3,000) is read before "buehl" (4,000), and its house 5 is in Bühl when
            // the town is read with the umlaut spelled.
            assertEquals(listOf(node(130)), found("linden", "5", "buehl").map { it.osm })
            // As typed, "loewen" (100) is read before "bern" (3,000) and finds Loewenweg 5; spelled, "lowen"
            // (5,000) is not read beside "bern".
            assertEquals(listOf(node(132)), found("loewen", "5", "bern").map { it.osm })
            // The words as typed are read as without spellings, in their own order and by their own
            // counts: "hueber" (2,500 as typed) is read before "linden" (3,000) however common its folded
            // "huber" is, and "graeber" (100 as typed) ranks above the 101 streets of "arbon" (1,050)
            // however many "graber" (1,000) has.
            assertEquals(listOf(node(133)), found("hueber", "5", "linden").map { it.osm })
            assertEquals(listOf(node(134)), found("graeber", "5", "arbon").map { it.osm })

            // Every house found as typed is still found, in its order, before any found by a spelling.
            val queries =
                listOf(
                    "muehlestrasse 5",
                    "muehle 5",
                    "muhlestrasse 5",
                    "muehlestrasse 5 zuerich",
                    "baeckerstrasse 5 muellerdorf",
                    "zuercher strasse 5",
                    "zuercher 5",
                    "baecker 5",
                    "baecker gasse 5",
                    "ueberlandstrasse 5",
                    "muellerweg 5",
                    "mueller 5",
                    "bahnhofstrasse 5 zuerich",
                    "bahnhofstrasse 5 kuesnacht",
                    "bahnhofstrasse 5 blue",
                    "blue 5",
                    "bluetenweg 5",
                    "rue 5",
                    "bahnhofstrasse 5 rue",
                    "ruetiweg 5 rueti",
                    "feuer 5",
                    "bahnhofstrasse 5 feuer",
                    "quelle 5",
                    "bahnhofstrasse 5 quelle",
                    "muehle oberwil 5",
                    "goettinger ost 5",
                    "mueller 5 zuerich",
                    "zuerich 5 mueller",
                    "kuehn 5 buhl",
                    "linden 5 buehl",
                    "loewen 5 bern",
                    "hueber 5 linden",
                    "graeber 5 arbon",
                    "kirchgasse 5 zuerich",
                    "bahnhofstrasse 5",
                ).map { it.split(' ') }
            val asTypedFound =
                queries.map { words ->
                    val asTyped = custom.houses(words, centre, 10, umlautSpellings = false).filter { it.house }
                    assertEquals(asTyped, found(*words.toTypedArray()).take(asTyped.size), words.joinToString(" "))
                    asTyped
                }
            assertTrue(asTypedFound.count { it.isNotEmpty() } >= 8, "the queries find houses as typed")

            // Common folded town word (> 2,000 streets) is not scanned once a rarer street word ran (even cold).
            val coldReader = JdbcSqliteReader(dbPath.toOkioPath())
            val cold = RegionSearchFile.open(coldReader)
            try {
                val before = coldReader.queries
                val foundCold =
                    cold.houses(listOf("kirchgasse", "5", "zuerich"), centre, 10).filter { it.house }.map { it.osm }
                assertEquals(listOf(node(121)), foundCold)
                val asked = coldReader.queries - before
                assertTrue(asked <= 18, "expected kirchgasse to avoid scanning 2,001 Zürich streets, ran $asked queries")
            } finally {
                cold.close()
            }
        } finally {
            custom.close()
        }
    }
}
