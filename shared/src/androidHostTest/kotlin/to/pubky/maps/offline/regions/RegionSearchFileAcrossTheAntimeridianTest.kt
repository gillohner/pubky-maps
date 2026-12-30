package to.pubky.maps.offline.regions

import okio.Path.Companion.toOkioPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.WordSearch
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.SearchArea
import java.io.File
import java.nio.file.Files
import java.sql.DriverManager
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * A region's search file on both sides of the 180° meridian (Taveuni, Fiji), searched from
 * 179.9995°: what lies 0.001° away at -179.9995° is nearer than what lies 0.8° away at 179.2°.
 * A search by word or by category with facts finds more far places than its query reads, and a
 * category read in boxes finds as many on the centre's side as it lists: a distance that does
 * not wrap leaves the near place out. Each look-up around a house reaches over the meridian, so a
 * box that is not split there misses what lies beyond it.
 */
class RegionSearchFileAcrossTheAntimeridianTest {
    private val dir: File = Files.createTempDirectory("region-search-180").toFile()
    private val file = RegionSearchFile.open(JdbcSqliteReader(antimeridianFile().toOkioPath()))

    /** Searched from beside the meridian on its east side, with no view, so only distance ranks. */
    private val taveuni = SearchArea(GeoPoint(LAT, 179.9995), zoom = 14.0, halfDiagonalMeters = 3_000.0)

    @AfterTest
    fun cleanUp() {
        runCatching { file.close() }
        dir.deleteRecursively()
    }

    @Test
    fun aHousesPlacesAndStreetAreFoundOverTheMeridian() {
        val found = file.houses(listOf("coastal", "7"), taveuni.centre, limit = 5)
        // The house at -179.9995°, then the dive shop at its address 106 m away at 179.9995°
        // (only the box beyond the meridian holds it), then its street: the piece 160 m away
        // over the meridian, not the one 1 km away on the house's own side.
        assertEquals(listOf(HOUSE, SHOP, NEAR_STREET), found.map { it.osm }, found.toString())
    }

    @Test
    fun aCategoryWithRequiredFactsListsTheNearestOverTheMeridianFirst() {
        val lpg =
            file.placesByTags(
                tags = listOf(OsmTag("amenity", "fuel")),
                area = taveuni,
                requiredFacts = mapOf("fuel:lpg" to setOf("yes", "only")),
            )
        // FAR_ROWS stations with LPG lie at 179.2°, more than the query reads (30 x 12).
        assertEquals(NEAR_FUEL, lpg.firstOrNull()?.osm, lpg.take(3).toString())
    }

    @Test
    fun aCommonCategoryReadInBoxesListsTheNearestOverTheMeridianFirst() {
        // The file's kind row counts 6000 cafés, more than are read through their kind (5000),
        // so the boxes around the centre are read, one on each side of the meridian. It holds 31:
        // the one beside the meridian and 30 on the centre's side 0.0395° away, as many as a
        // search lists.
        val cafes = file.placesByTags(listOf(OsmTag("amenity", "cafe")), taveuni)
        assertEquals(NEAR_CAFE, cafes.firstOrNull()?.osm, cafes.take(3).toString())
    }

    @Test
    fun aWordSearchListsTheNearestOverTheMeridianFirst() {
        val bars = WordSearch(file).search("lagoon", taveuni)
        // FAR_ROWS bars named Lagoon lie at 179.2°, more than a word's look-up reads (400).
        assertEquals(NEAR_BAR, bars.firstOrNull()?.osm, bars.take(3).toString())
    }

    private fun antimeridianFile(): File {
        val path = File(dir, "antimeridian.search.db")
        DriverManager.getConnection("jdbc:sqlite:${path.path}").use { db ->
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
                    "CREATE TABLE details (osm_id INTEGER NOT NULL, osm_type INTEGER NOT NULL, facts TEXT NOT NULL, " +
                        "PRIMARY KEY (osm_id, osm_type)) WITHOUT ROWID",
                    "INSERT INTO meta VALUES ('west','-1800000000'),('south','-170000000'),('east','1800000000'),('north','-160000000')",
                    "INSERT INTO kind VALUES (1,'amenity','bar',0,${FAR_ROWS + 1}),(2,'amenity','fuel',0,${FAR_ROWS + 1})," +
                        "(3,'shop','scuba_diving',0,1),(4,'highway','residential',1,2),(5,'amenity','cafe',0,6000)",
                    "INSERT INTO term VALUES (1,'coastal',2,1),(2,'lagoon',${FAR_ROWS + 1},0)",
                    "INSERT INTO street VALUES (1,'Coastal Road')",
                    "INSERT INTO street_word VALUES (1,1)",
                ).forEach(st::execute)

                // Each grid cell's places have consecutive ids; a place is (name, osm id, kind, longitude, street, number, osm type).
                val cells =
                    listOf(
                        // [-180.00°, -179.99°): the bar, the station and the café beside the meridian.
                        -1_799_995_000L to
                            listOf(
                                Place("Lagoon Bar Dateline", NEAR_BAR.id, 1, -1_799_995_000L),
                                Place("Dateline Fuel", NEAR_FUEL.id, 2, -1_799_995_000L),
                                Place("Dateline Cafe", NEAR_CAFE.id, 5, -1_799_995_000L),
                            ),
                        // [-179.99°, -179.98°): the piece of the street 1 km from the house on its own side.
                        -1_799_900_000L to listOf(Place("Coastal Road", FAR_STREET.id, 4, -1_799_900_000L, osmType = 1)),
                        // [179.20°, 179.21°): many bars and stations 0.8° away.
                        1_792_000_000L to
                            (1..FAR_ROWS).flatMap { i ->
                                listOf(
                                    Place("Lagoon Bar $i", 10_000L + i, 1, 1_792_000_000L),
                                    Place("Fuel $i", 20_000L + i, 2, 1_792_000_000L),
                                )
                            },
                        // [179.96°, 179.97°): as many cafés as a search lists, 0.0395° away on the centre's side.
                        1_799_600_000L to (1..WordSearch.RESULTS).map { i -> Place("Cafe $i", 30_000L + i, 5, 1_799_600_000L) },
                        // [179.99°, 180.00°): the dive shop at the house's address and the street's near piece.
                        1_799_990_000L to
                            listOf(
                                Place("Reef Dive Shop", SHOP.id, 3, 1_799_995_000L, street = 1, number = "7"),
                                Place("Coastal Road", NEAR_STREET.id, 4, 1_799_990_000L, osmType = 1),
                            ),
                    )
                val placeRows = ArrayList<String>()
                val cellRows = ArrayList<String>()
                val wordRows = ArrayList<Pair<Long, Long>>()
                val detailRows = ArrayList<String>()
                var id = 1L
                for ((lon, places) in cells) {
                    cellRows += "(${PLACE_ROW * CELL_COLUMNS + (lon + DATE_LINE) / CELL}, $id, ${places.size})"
                    for (place in places) {
                        placeRows +=
                            "($id,'${place.name}',NULL,${place.osmType},${place.osmId},${place.kind},$LAT_E7,${place.lon}," +
                            "NULL,${place.street ?: "NULL"},${place.number?.let { "'$it'" } ?: "NULL"},NULL)"
                        when {
                            place.name.startsWith("Lagoon") -> wordRows += 2L to id
                            place.name == "Coastal Road" -> wordRows += 1L to id
                        }
                        if (place.kind == 2L) detailRows += "(${place.osmId},0,'{\"fuel:lpg\":\"yes\"}')"
                        id++
                    }
                }
                st.execute("INSERT INTO cell VALUES ${cellRows.joinToString(",")}")
                st.execute("INSERT INTO place VALUES ${placeRows.joinToString(",")}")
                st.execute("INSERT INTO word VALUES ${wordRows.joinToString(",") { (term, place) -> "($term,$place)" }}")
                st.execute("INSERT INTO place_word VALUES ${wordRows.joinToString(",") { (term, place) -> "($place,$term)" }}")
                st.execute("INSERT INTO details VALUES ${detailRows.joinToString(",")}")
            }
            // Coastal Road 7 at -179.9995°: in the address cell from 180° west, 0.0005° east of its edge.
            val addressRow = (LAT_E7 + SOUTH_POLE) / ADDRESS_CELL
            db.prepareStatement("INSERT INTO address VALUES (?, ?)").use { ps ->
                ps.setLong(1, ADDRESS_STREET + addressRow * ADDRESS_CELL_COLUMNS)
                ps.setBytes(2, house("7", lat = LAT_E7 + SOUTH_POLE - addressRow * ADDRESS_CELL, lon = 5_000L, element = HOUSE.id * 4))
                ps.executeUpdate()
            }
        }
        return path
    }

    private class Place(
        val name: String,
        val osmId: Long,
        val kind: Long,
        val lon: Long,
        val street: Long? = null,
        val number: String? = null,
        val osmType: Int = 0,
    )

    /** One house of an `address` row: its number's length and bytes, then varints as the file packs them. */
    private fun house(
        number: String,
        lat: Long,
        lon: Long,
        element: Long,
    ): ByteArray {
        val out = ArrayList<Byte>()

        fun varint(value: Long) {
            var rest = value
            while (rest >= 0x80) {
                out += ((rest and 0x7f) or 0x80).toByte()
                rest = rest ushr 7
            }
            out += rest.toByte()
        }
        val bytes = number.encodeToByteArray()
        varint(bytes.size.toLong())
        bytes.forEach(out::add)
        varint(lat)
        varint(lon)
        varint(element)
        varint(0)
        return out.toByteArray()
    }

    private companion object {
        const val LAT = -16.79
        const val LAT_E7 = -167_900_000L
        const val SOUTH_POLE = 900_000_000L
        const val DATE_LINE = 1_800_000_000L
        const val CELL = 100_000L
        const val CELL_COLUMNS = 65_536L
        const val ADDRESS_CELL = 1_000_000L
        const val ADDRESS_CELL_COLUMNS = 4_096L
        const val ADDRESS_STREET = 8_388_608L

        /** The row of grid cells the places lie in. */
        const val PLACE_ROW = (LAT_E7 + SOUTH_POLE) / CELL

        /** More than the look-ups read: 400 places of a word, 30 x 12 of a category with facts. */
        val FAR_ROWS = maxOf(WordSearch.CANDIDATES, WordSearch.RESULTS * 12L) + 50

        val HOUSE = OsmId(OsmType.Node, 800)
        val SHOP = OsmId(OsmType.Node, 810)
        val NEAR_STREET = OsmId(OsmType.Way, 700)
        val FAR_STREET = OsmId(OsmType.Way, 701)
        val NEAR_BAR = OsmId(OsmType.Node, 900)
        val NEAR_FUEL = OsmId(OsmType.Node, 901)
        val NEAR_CAFE = OsmId(OsmType.Node, 902)
    }
}
