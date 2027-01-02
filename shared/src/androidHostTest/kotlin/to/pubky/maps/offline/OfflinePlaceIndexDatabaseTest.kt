package to.pubky.maps.offline

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import okio.Path.Companion.toOkioPath
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.offline.db.OfflinePlacesDatabase
import to.pubky.maps.offline.regions.JdbcSqliteReader
import to.pubky.maps.offline.regions.PmtilesArchive
import to.pubky.maps.offline.regions.RegionSearchFile
import to.pubky.maps.place.GeoBox
import to.pubky.maps.search.OsmTag
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchCategory
import to.pubky.maps.search.TagFacts
import to.pubky.maps.search.distanceMeters
import to.pubky.maps.search.extraDetailKeysFor
import to.pubky.maps.search.overpassCategoryQuery
import to.pubky.maps.search.parseOverpassCategory
import to.pubky.maps.search.searchCategoryByRules
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.file.Files
import java.sql.DriverManager
import java.util.Properties
import java.util.zip.DeflaterOutputStream
import java.util.zip.GZIPOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.measureTime

/** The offline places on this machine's SQLite (the app uses Android's), and MapLibre's database as MapLibre lays it out. */
class OfflinePlaceIndexDatabaseTest {
    private val dir: File = Files.createTempDirectory("offline-places").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun index(): SqlOfflinePlaceIndex {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "offline-places.db").path}", Properties())
        OfflinePlacesDatabase.Schema.create(driver)
        return SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
    }

    private val zurich = SearchArea(GeoPoint(47.3769, 8.5417), zoom = 14.0, halfDiagonalMeters = 3_000.0)

    private fun place(
        name: String,
        lat: Double,
        lon: Double,
        osm: Long? = null,
        key: String = "amenity",
        value: String = "cafe",
        category: String? = "Café",
    ) = OfflinePlace(name, osm?.let { OsmId(OsmType.Node, it) }, key, value, category, GeoPoint(lat, lon))

    private fun SqlOfflinePlaceIndex.find(query: String) = runBlocking { search(query, zurich) }?.map { it.name }

    @Test
    fun findsPlacesByTheStartOfTheirWordsNearestFirst() {
        val index = index()
        assertNull(index.find("cafe"), "no area: nothing to search")
        index.replace(
            "a",
            0,
            sequenceOf(
                place("Café Rosa", 47.40, 8.54, osm = 1),
                place("Rosa Bar", 47.3770, 8.5418, osm = 2, value = "bar", category = "Bar"),
                place("Grand Café Odeon", 47.3667, 8.5458, osm = 3),
                place("Bahnhofstrasse", 47.3720, 8.5390, key = "highway", value = "minor", category = "Street"),
                place("Brunnen", 47.3769, 8.5417, osm = 4, value = "fountain", category = "Fountain"),
            ),
        )
        assertEquals(mapOf("a" to 0L), index.areas())
        assertEquals(listOf("Rosa Bar", "Café Rosa"), index.find("rosa"))
        assertEquals(listOf("Rosa Bar", "Café Rosa"), index.find("ROS"))
        // Accents and case do not count, every word must start a word of the name or category.
        assertEquals(listOf("Grand Café Odeon", "Café Rosa"), index.find("cafe"))
        assertEquals(listOf("Café Rosa"), index.find("caf ros"))
        assertEquals(listOf("Bahnhofstrasse"), index.find("street"))
        assertEquals(emptyList(), index.find("hofstrasse"))
        assertEquals(emptyList(), index.find("  "))
    }

    @Test
    fun findsPlacesByOsmTagsAcrossAreas() {
        val index = index()
        index.replace(
            "a",
            0,
            sequenceOf(
                place("Apotheke", 47.3769, 8.5417, osm = 10, key = "amenity", value = "pharmacy", category = "Pharmacy"),
                place("Rosa", 47.3775, 8.5425, osm = 11, key = "amenity", value = "cafe", category = "Café"),
                place("Gesundbrunnen", 47.3820, 8.5460, osm = 12, key = "amenity", value = "pharmacy", category = "Pharmacy"),
            ),
        )
        val pharmacies = runBlocking { index.searchCategory(listOf(OsmTag("amenity", "pharmacy")), zurich) }
        assertEquals(listOf("Apotheke", "Gesundbrunnen"), pharmacies?.map { it.name })
    }

    @Test
    fun filtersCategoryByRequiredFactsUsingKeptDetailsForLpg() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "lpg.db").path}", Properties())
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        val nonLpgStations =
            (1..220).map { i ->
                place(
                    "Petrol Only $i",
                    47.3769 + i * 0.00001,
                    8.5417,
                    osm = 100L + i,
                    key = "amenity",
                    value = "fuel",
                    category = "Petrol station",
                )
            }
        index.replace(
            "a",
            0,
            (
                nonLpgStations +
                    listOf(
                        place("Shell Autogas", 47.3810, 8.5450, osm = 21, key = "amenity", value = "fuel", category = "Petrol station"),
                        place("TotalEnergies LPG", 47.3820, 8.5460, osm = 22, key = "amenity", value = "fuel", category = "Petrol station"),
                    )
            ).asSequence(),
        )
        SqlOfflineDetails(driver).replace(
            "a",
            100,
            listOf(
                ElementDetails(OsmId(OsmType.Node, 101), mapOf("fuel:lpg" to "no", "fuel:diesel" to "yes")),
                ElementDetails(OsmId(OsmType.Node, 21), mapOf("fuel:lpg" to "yes", "fuel:diesel" to "yes")),
                ElementDetails(OsmId(OsmType.Node, 22), mapOf("fuel:lpg" to "only")),
            ),
        )
        val lpg =
            runBlocking {
                index.searchCategory(
                    listOf(OsmTag("amenity", "fuel")),
                    zurich,
                    requiredFacts = mapOf("fuel:lpg" to setOf("yes", "only")),
                )
            }
        assertEquals(listOf("Shell Autogas", "TotalEnergies LPG"), lpg?.map { it.name })
        assertEquals("yes", lpg?.first()?.facts?.get("fuel:lpg"))
        driver.close()
    }

    @Test
    fun findsPlacesWithSemicolonDelimitedOsmTagsAcrossAreasAndRequiredFacts() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "semicolon.db").path}", Properties())
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        val view = GeoBox(west = 8.535, south = 47.372, east = 8.550, north = 47.382)
        val viewArea = zurich.copy(view = view)
        index.replace(
            "a",
            0,
            sequenceOf(
                place("Bistro Café", 47.3770, 8.5420, osm = 1, key = "amenity", value = "restaurant;cafe", category = "Restaurant"),
                place("Night Bar", 47.3780, 8.5430, osm = 2, key = "amenity", value = "bar; Cafe ", category = "Bar"),
                place("Outside Café", 47.3900, 8.5600, osm = 3, key = "amenity", value = "bakery;cafe", category = "Bakery"),
                place("Plain Cafeteria", 47.3775, 8.5425, osm = 4, key = "amenity", value = "cafeteria", category = "Cafeteria"),
                place("Shop Café", 47.3776, 8.5426, osm = 5, key = "shop", value = "cafe", category = "Shop"),
                place("Wash & Fuel", 47.3772, 8.5422, osm = 6, key = "amenity", value = "fuel;car_wash", category = "Petrol station"),
                place("Outside Wash", 47.3910, 8.5610, osm = 7, key = "amenity", value = "car_wash;fuel", category = "Car wash"),
                place("Bad Fuel", 47.3773, 8.5423, osm = 8, key = "amenity", value = "fuel;car_wash", category = "Petrol station"),
            ),
        )
        SqlOfflineDetails(driver).replace(
            "a",
            100,
            listOf(
                ElementDetails(OsmId(OsmType.Node, 6), mapOf("fuel:lpg" to "yes")),
                ElementDetails(OsmId(OsmType.Node, 7), mapOf("fuel:lpg" to "only")),
                ElementDetails(OsmId(OsmType.Node, 8), mapOf("fuel:lpg" to "no")),
            ),
        )

        val cafesNoView = runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), zurich) }
        assertEquals(listOf("Bistro Café", "Night Bar", "Outside Café"), cafesNoView?.map { it.name })
        assertEquals("restaurant;cafe", cafesNoView?.first()?.value)

        val cafesWithView = runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), viewArea) }
        assertEquals(listOf("Bistro Café", "Night Bar", "Outside Café"), cafesWithView?.map { it.name })

        // Requesting both tags in a semicolon list returns each matching place once.
        val foodOrDrink =
            runBlocking { index.searchCategory(listOf(OsmTag("amenity", "restaurant"), OsmTag("amenity", "cafe")), viewArea) }
        assertEquals(listOf("Bistro Café", "Night Bar", "Outside Café"), foodOrDrink?.map { it.name })

        // Substrings and other keys do not match.
        assertEquals(emptyList(), runBlocking { index.searchCategory(listOf(OsmTag("amenity", "caf")), viewArea) })

        val lpgNoView =
            runBlocking {
                index.searchCategory(
                    listOf(OsmTag("amenity", "fuel")),
                    zurich,
                    requiredFacts = mapOf("fuel:lpg" to setOf("yes", "only")),
                )
            }
        assertEquals(listOf("Wash & Fuel", "Outside Wash"), lpgNoView?.map { it.name })

        val lpgWithView =
            runBlocking {
                index.searchCategory(
                    listOf(OsmTag("amenity", "fuel")),
                    viewArea,
                    requiredFacts = mapOf("fuel:lpg" to setOf("yes", "only")),
                )
            }
        assertEquals(listOf("Wash & Fuel", "Outside Wash"), lpgWithView?.map { it.name })

        fun tagRowCount(
            where: String = "",
            vararg args: String,
        ): Long =
            driver
                .executeQuery(
                    null,
                    if (where.isEmpty()) "SELECT COUNT(*) FROM place_tag_value" else "SELECT COUNT(*) FROM place_tag_value WHERE $where",
                    { cursor ->
                        app.cash.sqldelight.db.QueryResult.Value(
                            if (cursor.next().value) cursor.getLong(0)!! else 0L,
                        )
                    },
                    args.size,
                    { args.forEachIndexed { i, value -> bindString(i, value) } },
                ).value

        // Replacing or deleting the area removes the old tag index rows cleanly without leaving orphans.
        assertEquals(14L, tagRowCount())
        assertEquals(14L, tagRowCount("place IN (SELECT id FROM place WHERE area = ?)", "a"))
        index.replace("b", 1, sequenceOf(place("Other Café", 47.3771, 8.5421, osm = 20, key = "amenity", value = "pub;cafe")))
        assertEquals(16L, tagRowCount())
        assertEquals(14L, tagRowCount("place IN (SELECT id FROM place WHERE area = ?)", "a"))
        assertEquals(2L, tagRowCount("place IN (SELECT id FROM place WHERE area = ?)", "b"))
        index.replace("a", 2, sequenceOf(place("Only Bakery", 47.3770, 8.5420, osm = 1, key = "amenity", value = "bakery")))
        assertEquals(3L, tagRowCount())
        assertEquals(1L, tagRowCount("place IN (SELECT id FROM place WHERE area = ?)", "a"))
        assertEquals(2L, tagRowCount("place IN (SELECT id FROM place WHERE area = ?)", "b"))
        assertEquals(0L, tagRowCount("place NOT IN (SELECT id FROM place)"))
        assertEquals(listOf("Other Café"), runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), zurich) }?.map { it.name })
        index.delete("b")
        assertEquals(1L, tagRowCount())
        assertEquals(1L, tagRowCount("place IN (SELECT id FROM place WHERE area = ?)", "a"))
        assertEquals(0L, tagRowCount("place IN (SELECT id FROM place WHERE area = ?)", "b"))
        assertEquals(0L, tagRowCount("place NOT IN (SELECT id FROM place)"))
        assertEquals(emptyList(), runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), zurich) })
        index.delete("a")
        assertEquals(0L, tagRowCount())
        driver.close()
    }

    @Test
    fun anAreaIsReplacedAndDeletedAsAWholeAndAPlaceSeenTwiceIsStoredOnce() {
        val index = index()
        index.replace(
            "a",
            0,
            sequenceOf(
                place("Café Rosa", 47.38, 8.54, osm = 1),
                place("Café Rosa", 47.38, 8.54, osm = 1),
                place("Beck", 47.38, 8.54, osm = 2),
            ),
        )
        assertEquals(listOf("Café Rosa"), index.find("rosa"))
        index.replace("b", 0, sequenceOf(place("Café Zürichsee", 47.36, 8.54, osm = 3)))
        index.replace("a", 7, sequenceOf(place("Beck Neu", 47.38, 8.54, osm = 2)))
        assertEquals(emptyList(), index.find("rosa"))
        assertEquals(listOf("Beck Neu"), index.find("beck"))
        assertEquals(mapOf("a" to 7L, "b" to 0L), index.areas())
        index.delete("a")
        assertEquals(mapOf("b" to 0L), index.areas())
        assertEquals(emptyList(), index.find("beck"))
        assertEquals(listOf("Café Zürichsee"), index.find("cafe"))
    }

    @Test
    fun aStreetCutIntoTilesIsOneResult() {
        val index = index()
        index.replace(
            "a",
            0,
            sequenceOf(
                place("Bahnhofstrasse", 47.3720, 8.5390, key = "highway", value = "minor", category = "Street"),
                // In the next tile: another sameness, so only the search's distance check makes it one.
                place("Bahnhofstrasse", 47.3760, 8.5395, key = "highway", value = "minor", category = "Street"),
                // Another town's street of the same name.
                place("Bahnhofstrasse", 47.4500, 8.5600, key = "highway", value = "minor", category = "Street"),
            ),
        )
        // The piece nearest the map centre stands for the street.
        val found = runBlocking { index.search("bahnhofstrasse", zurich) }!!
        assertEquals(listOf(47.3760, 47.4500), found.map { it.point.lat })
    }

    @Test
    fun theRarestWordFindsAPlaceAndAnExactNamePassesTheCut() {
        val index = index()
        val restaurants =
            (0 until 500).map { i ->
                place("Restaurant $i", 47.37 + i * 0.0001, 8.54, osm = i + 10L, value = "restaurant", category = "Restaurant")
            }
        val stops =
            (0 until 450).map { i ->
                place(
                    "Ustermatt $i",
                    47.37 + i * 0.0001,
                    8.55,
                    osm = i + 1_000L,
                    key = "highway",
                    value = "bus_stop",
                    category = "Bus stop",
                )
            }
        index.replace(
            "a",
            0,
            (
                restaurants + stops +
                    place("Krone", 47.45, 8.70, osm = 1, value = "restaurant", category = "Restaurant") +
                    place("Uster", 47.35, 8.72, osm = 2, key = "place", value = "town", category = "Town")
            ).asSequence(),
        )
        // "restaurant" is in 501 places, "krone" in one: the Krone beyond the nearest 400 restaurants is found.
        assertEquals(listOf("Krone"), index.find("restaurant krone"))
        // The town is farther than the 450 stops whose name starts with its name, and named exactly so.
        assertEquals("Uster", index.find("uster")?.first())
    }

    @Test
    fun placesKeepTheirDistrictAndTownAndAreFoundByThem() {
        val index = index()
        index.replace(
            "a",
            0,
            sequenceOf(
                place("Kunsthaus Zürich", 47.3703, 8.5481, osm = 1, key = "tourism", value = "museum", category = "Museum"),
                place("Bahnhofstrasse", 47.3720, 8.5390, key = "highway", value = "minor", category = "Street"),
                place("Bahnhofstrasse", 47.4995, 8.7235, key = "highway", value = "minor", category = "Street"),
                // The labels come after the places they name, as the tiles give them in any order.
                place("Zürich", 47.3700, 8.5400, osm = 10, key = "place", value = "city", category = null),
                place("Hottingen", 47.3700, 8.5600, osm = 11, key = "place", value = "quarter", category = null),
                place("Winterthur", 47.5000, 8.7240, osm = 12, key = "place", value = "town", category = null),
            ),
        )
        val all = runBlocking { index.search("bahnhofstrasse", zurich) }!!
        assertEquals(listOf("Zürich", "Winterthur"), all.map { it.locality })
        assertEquals(listOf(47.4995), runBlocking { index.search("bahnhofstrasse winterthur", zurich) }!!.map { it.point.lat })
        assertEquals(listOf("Hottingen, Zürich"), runBlocking { index.search("kunsthaus", zurich) }!!.map { it.locality })
        // A district's label is in its town; a town's label in nothing.
        assertEquals(listOf("Zürich"), runBlocking { index.search("hottingen", zurich) }!!.map { it.locality })
        assertEquals(listOf(null), runBlocking { index.search("winterthur", zurich) }!!.map { it.locality })
        // A district's or town's name alone finds the district or town, not every place in it.
        assertEquals(listOf("Hottingen"), index.find("hottingen"))
        assertEquals(listOf("Winterthur"), index.find("winterthur"))
    }

    @Test
    fun aTownIsFoundByTheStartOfItsNameAmongThePlacesThatLieInIt() {
        val index = index()
        val shops =
            (0 until 450).map { i ->
                place("Shop $i", 47.3700 + i * 0.00001, 8.5400, osm = i + 100L, value = "shop", category = "Shop")
            }
        index.replace(
            "a",
            0,
            (
                shops +
                    place("Zürichstrasse", 47.3600, 8.5300, key = "highway", value = "minor", category = "Street") +
                    place("Zürich", 47.3500, 8.5400, osm = 1, key = "place", value = "city", category = null)
            ).asSequence(),
        )
        // Every shop lies in Zürich and is nearer the map centre than the label and the street.
        assertEquals(setOf("Zürich"), runBlocking { index.search("shop", zurich) }!!.map { it.locality }.toSet())
        assertEquals(setOf("Zürich", "Zürichstrasse"), index.find("zur")?.toSet())
        assertEquals(listOf("Zürich", "Zürichstrasse"), index.find("zürich"))
    }

    @Test
    fun aTownComesBeforeThePlacesNamedAfterIt() {
        val index = index()
        // 450 stops named after the town, all nearer the map centre than its label.
        val stops =
            (0 until 450).map { i ->
                place(
                    "Zürich, Halt $i",
                    47.3700 + i * 0.00001,
                    8.5400,
                    osm = i + 100L,
                    key = "highway",
                    value = "bus_stop",
                    category = "Bus stop",
                )
            }
        val city = place("Zürich", 47.3200, 8.5400, osm = 1, key = "place", value = "city", category = null)
        index.replace("a", 0, (stops + city + place("Café Rosa", 47.3210, 8.5410, osm = 2)).asSequence())
        assertEquals("Zürich", index.find("zürich")?.first())
        // And the other words of a query naming it still match the places in it (the lookup
        // around a town is theOtherWordsAreLookedUpAroundATownNamed's).
        assertEquals(listOf("Café Rosa"), index.find("cafe zurich"))
    }

    @Test
    fun aShortbreadCapitalNamesThePlacesInItAndIsLookedUpAround() {
        val index = index()
        // A VersaTiles (Shortbread) tile over Zürich, whose label is a `state_capital`.
        val tile =
            vectorTile(
                mapOf(
                    "pois" to
                        listOf(
                            TestFeature(11, mapOf("name" to "Kunsthaus", "tourism" to "museum"), listOf(3000 to 3000)),
                            TestFeature(21, mapOf("name" to "Café Rosa", "amenity" to "cafe"), listOf(3050 to 3050)),
                        ),
                    "place_labels" to
                        listOf(
                            TestFeature(31, mapOf("name" to "Zürich", "kind" to "state_capital"), listOf(2000 to 2000)),
                            TestFeature(41, mapOf("name" to "Hottingen", "kind" to "quarter"), listOf(3100 to 3100)),
                        ),
                ),
            )
        // The map is on Winterthur, 20 km away, among 450 cafés of its own.
        val winterthur = SearchArea(GeoPoint(47.5000, 8.7240), zoom = 14.0, halfDiagonalMeters = 3_000.0)
        val near = (0 until 450).map { i -> place("Café $i", 47.5000 + i * 0.00001, 8.7240, osm = i + 100L) }
        index.replace("a", 0, (near + placesOfTile(14, 8580, 5737, decodeVectorTile(tile))).asSequence())
        val museum = runBlocking { index.search("kunsthaus", winterthur) }!!
        assertEquals(listOf("Hottingen, Zürich"), museum.map { it.locality })
        assertEquals("city", runBlocking { index.search("zürich", winterthur) }!!.first().photonType)
        // "cafe zurich" looks around the capital, past the cafés nearer the map.
        assertEquals(listOf("Café Rosa"), runBlocking { index.search("cafe zurich", winterthur) }!!.map { it.name })
    }

    @Test
    fun theOtherWordsAreLookedUpAroundATownNamed() {
        val index = index()
        // 450 cafés around the map centre, and two in Uster, 20 km away.
        val near = (0 until 450).map { i -> place("Café $i", 47.3700 + i * 0.00001, 8.5400, osm = i + 100L) }
        index.replace(
            "a",
            0,
            (
                near +
                    place("Café Uster", 47.3500, 8.7200, osm = 1) +
                    place("Café am Stadtpark", 47.3510, 8.7210, osm = 2) +
                    place("Uster", 47.3505, 8.7205, osm = 3, key = "place", value = "town", category = null)
            ).asSequence(),
        )
        assertEquals(setOf("Café Uster", "Café am Stadtpark"), index.find("cafe uster")?.toSet())
        assertEquals(listOf("Café am Stadtpark"), index.find("cafe stadtpark uster"))
    }

    @Test
    fun aPlacePageGetsTheLocalityOfItsElementElseOfItsPointNearTheAreasPlaces() {
        val index = index()
        assertNull(index.localityOf(OsmId(OsmType.Node, 1), GeoPoint(47.3703, 8.5481), null), "no area")
        index.replace(
            "a",
            0,
            sequenceOf(
                place("Kunsthaus Zürich", 47.3703, 8.5481, osm = 1, key = "tourism", value = "museum", category = "Museum"),
                place("Bahnhofstrasse", 47.3720, 8.5390, key = "highway", value = "minor", category = "Street"),
                place("Zürich", 47.3700, 8.5400, osm = 10, key = "place", value = "city", category = null),
                place("Hottingen", 47.3700, 8.5600, osm = 11, key = "place", value = "quarter", category = null),
                place("Winterthur", 47.5000, 8.7240, osm = 12, key = "place", value = "town", category = null),
            ),
        )
        // The element's stored locality, as offline search shows it; a town's label is in nothing.
        assertEquals("Hottingen, Zürich", index.localityOf(OsmId(OsmType.Node, 1), GeoPoint(0.0, 0.0), null))
        assertNull(index.localityOf(OsmId(OsmType.Node, 12), GeoPoint(47.5000, 8.7240), "Winterthur"))
        // Another type with the same id is another element: looked up by its point.
        assertEquals("Zürich", index.localityOf(OsmId(OsmType.Way, 1), GeoPoint(47.3722, 8.5392), null))
        // A Pubky pin or a dropped pin next to the Bahnhofstrasse, which the tiles have no element of.
        assertEquals("Zürich", index.localityOf(null, GeoPoint(47.3725, 8.5395), null))
        assertEquals("Hottingen, Zürich", index.localityOf(OsmId(OsmType.Node, 99), GeoPoint(47.3705, 8.5490), null))
        // 2 km from every place of the area, where a label outside its tiles could be nearer.
        assertNull(index.localityOf(null, GeoPoint(47.3900, 8.5390), null))
        // A town's or district's page opened from its relation, which the tiles do not have.
        assertNull(index.localityOf(OsmId(OsmType.Relation, 1682248), GeoPoint(47.3720, 8.5400), "Zürich"))
        assertEquals("Zürich", index.localityOf(OsmId(OsmType.Relation, 1701), GeoPoint(47.3705, 8.5590), "Hottingen"))
        assertEquals("Hottingen, Zürich", index.localityOf(OsmId(OsmType.Node, 99), GeoPoint(47.3705, 8.5490), "Café Rosa"))
        // A café at the edge of area b, which has no label reaching it; area c's town does.
        index.replace("b", 0, sequenceOf(place("Café am Rand", 47.2000, 8.6000, osm = 77)))
        assertNull(runBlocking { index.search("rand", zurich) }!!.single().locality)
        index.replace(
            "c",
            0,
            sequenceOf(
                place("Café Mitte", 47.2050, 8.6050, osm = 78),
                place("Meilen", 47.2100, 8.6100, osm = 79, key = "place", value = "town", category = null),
            ),
        )
        assertEquals("Meilen", index.localityOf(OsmId(OsmType.Node, 77), GeoPoint(47.2000, 8.6000), "Café am Rand"))
        index.delete("a")
        assertNull(index.localityOf(OsmId(OsmType.Node, 1), GeoPoint(47.3703, 8.5481), null))
    }

    @Test
    fun aVersionTwoDatabaseKeepsItsPlacesAndGetsTheIndexesOfAPlacePage() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v2.db").path}", Properties())
        // The schema of version 2.
        listOf(
            "CREATE TABLE area (id TEXT NOT NULL PRIMARY KEY, new_data_at INTEGER NOT NULL)",
            "CREATE TABLE place (id INTEGER PRIMARY KEY AUTOINCREMENT, area TEXT NOT NULL, name TEXT NOT NULL, osm_type TEXT, " +
                "osm_id INTEGER, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, category TEXT, lat REAL NOT NULL, lon REAL NOT NULL, " +
                "locality TEXT)",
            "CREATE INDEX place_area ON place(area)",
            "CREATE TABLE word (word TEXT NOT NULL, place INTEGER NOT NULL)",
            "CREATE INDEX word_word ON word(word)",
            "CREATE INDEX word_place ON word(place)",
            "INSERT INTO area VALUES ('a', 5)",
            "INSERT INTO place VALUES (1, 'a', 'Café Rosa', 'Node', 1, 'amenity', 'cafe', 'Café', 47.3700, 8.5410, 'Zürich')",
            "INSERT INTO place VALUES (2, 'a', 'Zürich', 'Node', 10, 'place', 'city', NULL, 47.3700, 8.5400, NULL)",
            "INSERT INTO word VALUES ('rosa', 1)",
        ).forEach { driver.execute(null, it, 0) }
        assertEquals(7L, OfflinePlacesDatabase.Schema.version)

        OfflinePlacesDatabase.Schema.migrate(driver, 2, OfflinePlacesDatabase.Schema.version)

        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        assertEquals(mapOf("a" to 5L), index.areas())
        assertEquals(listOf("Café Rosa"), index.find("rosa"))
        assertEquals(listOf("Café Rosa"), runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), zurich) }?.map { it.name })
        assertEquals("Zürich", index.localityOf(OsmId(OsmType.Node, 1), GeoPoint(47.3700, 8.5410), null))
        assertEquals("Zürich", index.localityOf(null, GeoPoint(47.3710, 8.5420), null))
        val indexes =
            driver
                .executeQuery(null, "SELECT name FROM sqlite_master WHERE type = 'index' AND name LIKE 'place_%'", { c ->
                    app.cash.sqldelight.db.QueryResult
                        .Value(buildList { while (c.next().value) add(c.getString(0)!!) })
                }, 0)
                .value
        assertEquals(
            setOf("place_area", "place_osm", "place_point", "place_label", "place_tag_value_lookup", "place_tag_value_place"),
            indexes.toSet(),
        )
    }

    @Test
    fun aVersionSixDatabaseSplitsSemicolonTagsIntoPlaceTagValueOnMigration() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v6.db").path}", Properties())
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
            "CREATE TABLE details_area (id TEXT NOT NULL PRIMARY KEY, fetched_at INTEGER NOT NULL, asked_plugs INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE details (area TEXT NOT NULL, osm_type TEXT NOT NULL, osm_id INTEGER NOT NULL, facts TEXT NOT NULL)",
            "CREATE INDEX details_osm ON details(osm_id, osm_type)",
            "CREATE INDEX details_by_area ON details(area)",
            "INSERT INTO area VALUES ('a', 5)",
            "INSERT INTO place VALUES (1, 'a', 'Bistro Café', 'Node', 1, 'amenity', 'restaurant;cafe', 'Restaurant', 47.3770, 8.5420, 'Zürich')",
            "INSERT INTO place VALUES (2, 'a', 'Dup Café', 'Node', 2, 'Amenity ', 'cafe; Cafe ; ', 'Café', 47.3780, 8.5430, 'Zürich')",
            "INSERT INTO place VALUES (3, 'a', 'Empty Tag', 'Node', 3, 'amenity', ' ; ', NULL, 47.3790, 8.5440, 'Zürich')",
            "INSERT INTO place VALUES (4, 'a', 'Blank Key', 'Node', 4, '   ', 'cafe', NULL, 47.3795, 8.5445, 'Zürich')",
        ).forEach { driver.execute(null, it, 0) }

        OfflinePlacesDatabase.Schema.migrate(driver, 6, OfflinePlacesDatabase.Schema.version)

        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        val cafes = runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), zurich) }
        assertEquals(listOf("Bistro Café", "Dup Café"), cafes?.map { it.name })
        assertEquals("restaurant;cafe", cafes?.first()?.value)
        assertEquals(
            listOf("Bistro Café"),
            runBlocking { index.searchCategory(listOf(OsmTag("amenity", "restaurant")), zurich) }?.map { it.name },
        )
        assertEquals(emptyList(), runBlocking { index.searchCategory(listOf(OsmTag(" ", "cafe")), zurich) })
        driver.close()
    }

    @Test
    fun aVersionOneDatabaseIsEmptiedSoItsAreasAreReadAgain() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v1.db").path}", Properties())
        // The schema the first released offline places had.
        listOf(
            "CREATE TABLE area (id TEXT NOT NULL PRIMARY KEY, new_data_at INTEGER NOT NULL)",
            "CREATE TABLE place (id INTEGER PRIMARY KEY AUTOINCREMENT, area TEXT NOT NULL, name TEXT NOT NULL, osm_type TEXT, " +
                "osm_id INTEGER, tag_key TEXT NOT NULL, tag_value TEXT NOT NULL, category TEXT, lat REAL NOT NULL, lon REAL NOT NULL)",
            "CREATE INDEX place_area ON place(area)",
            "CREATE TABLE word (word TEXT NOT NULL, place INTEGER NOT NULL)",
            "CREATE INDEX word_word ON word(word)",
            "CREATE INDEX word_place ON word(place)",
            "INSERT INTO area VALUES ('a', 5)",
            "INSERT INTO place VALUES (1, 'a', 'Café Rosa', 'node', 1, 'amenity', 'cafe', 'Café', 47.37, 8.54)",
            "INSERT INTO word VALUES ('rosa', 1)",
        ).forEach { driver.execute(null, it, 0) }
        OfflinePlacesDatabase.Schema.migrate(driver, 1, OfflinePlacesDatabase.Schema.version)

        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        // No area: the indexer reads every Ready area's places again, now with their localities.
        assertEquals(emptyMap(), index.areas())
        index.replace(
            "a",
            6,
            sequenceOf(
                place("Café Rosa", 47.3700, 8.5410, osm = 1),
                place("Zürich", 47.3700, 8.5400, osm = 10, key = "place", value = "city", category = null),
            ),
        )
        assertEquals(listOf("Zürich"), runBlocking { index.search("rosa", zurich) }!!.map { it.locality })
    }

    @Test
    fun thePlacesInViewComeFirstAlsoWhenOthersOutsideItAreNearerItsCentre() {
        // A phone held upright at zoom 14 (1.3 km wide, 3 km tall): 40 bakeries in view near its top
        // and bottom edges, 40 just outside its sides, nearer the centre than those in view.
        val view = GeoBox(west = 8.5329, south = 47.3636, east = 8.5505, north = 47.3902)
        val area = zurich.copy(halfDiagonalMeters = 1_620.0, view = view)
        val inView =
            (0 until 40).map { i ->
                place("Bäckerei oben $i", 47.3769 + (if (i % 2 == 0) 1 else -1) * (0.0110 + i * 0.00005), 8.534 + i * 0.0004)
            }
        val beside =
            (0 until 40).map { i ->
                place("Bäckerei daneben $i", 47.3740 + i * 0.00015, 8.5417 + (if (i % 2 == 0) 1 else -1) * (0.0095 + i * 0.00003))
            }
        val index = index()
        index.replace("a", 0, (inView + beside).asSequence())

        fun nearest(places: List<OfflinePlace>) = places.sortedBy { distanceMeters(it.point, area.centre) }.take(30).map { it.name }
        val found = runBlocking { index.search("bäckerei", area) }!!.map { it.name }
        // The map's own places first, nearest its centre first, as many as the ranking can list in view;
        // the nearest of those beside it after them, for the places elsewhere.
        assertEquals(nearest(inView), found.take(30))
        assertEquals(nearest(beside), found.drop(30))
        // Without a view, the nearest to the centre.
        assertEquals(nearest(beside), index.find("bäckerei"))
        // A street cut into tiles, its nearest piece beside the view: its piece in view is the result.
        index.replace(
            "b",
            0,
            sequenceOf(
                place("Seestrasse", 47.3769, 8.5320, key = "highway", value = "minor", category = "Street"),
                place("Seestrasse", 47.3680, 8.5335, key = "highway", value = "minor", category = "Street"),
            ),
        )
        assertEquals(listOf(GeoPoint(47.3680, 8.5335)), runBlocking { index.search("seestrasse", area) }!!.map { it.point })
    }

    @Test
    fun aCommonWordsPlacesInViewAreReadBeyondTheNearestToTheCentre() {
        // The upright zoom-14 view (1.3 km wide, 3 km tall). The word's nearest 400 to the centre
        // are 10 in view near the centre and 390 of 500 just beside the view's sides; 60 more lie in view
        // near its top and bottom, farther than all of those. 5,100 elsewhere make the word common,
        // so the nearest are read in boxes, the box around the centre cut to the view for the view's.
        // The nearest 400 reach past the view's sides, so they are not the view's nearest.
        val view = GeoBox(west = 8.5329, south = 47.3636, east = 8.5505, north = 47.3902)
        val area = zurich.copy(halfDiagonalMeters = 1_620.0, view = view)
        val random = Random(37)

        fun sign(i: Int) = if (i % 2 == 0) 1 else -1
        val nearCentre = (0 until 10).map { i -> GeoPoint(47.3769 + sign(i) * 0.002, 8.5417 + (i - 5) * 0.0005 + i * 0.00001) }
        val beside =
            (0 until 500).map { i ->
                GeoPoint(
                    47.3769 + (random.nextDouble() - 0.5) * 0.006,
                    8.5417 + sign(i) * (0.0090 + random.nextDouble() * 0.001),
                )
            }
        val farInView =
            (0 until 60).map { i ->
                GeoPoint(
                    47.3769 + sign(i) * (0.0110 + random.nextDouble() * 0.002),
                    8.5417 + (random.nextDouble() - 0.5) * 0.008,
                )
            }
        val elsewhere = (0 until 5_100).map { GeoPoint(47.0 + random.nextDouble() * 0.1, 8.0 + random.nextDouble() * 0.1) }
        val all = nearCentre + beside + farInView + elsewhere
        assertTrue((nearCentre + farInView).all(view::contains) && beside.none(view::contains))
        val index = index()
        index.replace("a", 0, all.asSequence().mapIndexed { i, p -> place("Bäckerei $i", p.lat, p.lon, osm = i.toLong() + 1) })

        fun nearest(points: List<GeoPoint>) = points.sortedBy { distanceMeters(it, area.centre) }.take(30)
        val inView = nearest(nearCentre + farInView)
        assertTrue(inView.count { it in farInView } == 20, "the view's nearest 30 are mostly beyond the nearest 400")
        JdbcSqliteDriver("jdbc:sqlite:${File(dir, "offline-places.db").path}", Properties()).use { driver ->
            val readEverything = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined, boxFrom = Long.MAX_VALUE)
            for ((how, search) in listOf("in boxes" to index, "through the word's index" to readEverything)) {
                val found = runBlocking { search.search("bäckerei", area) }!!.map { it.point }
                assertEquals(inView, found.take(30), how)
                assertEquals(nearest(beside), found.drop(30), how)
            }
        }
    }

    @Test
    fun aCityOfPlacesIsSearchedWellUnderATenthOfASecond() {
        val index = index()
        val places =
            (0 until 60_000).asSequence().map { i ->
                place("Place $i ${WORDS[i % WORDS.size]}", 47.30 + (i % 300) * 0.0005, 8.45 + (i / 300) * 0.0008, osm = i.toLong() + 1)
            }
        // A town every 2 km, so each place has a locality.
        val towns =
            (0 until 64).asSequence().map { i ->
                place(
                    TOWNS[i % TOWNS.size],
                    47.30 + (i % 8) * 0.018,
                    8.45 + (i / 8) * 0.026,
                    osm = 1_000_000L + i,
                    key = "place",
                    value = "town",
                    category = null,
                )
            }
        val stored = measureTime { index.replace("a", 0, places + towns) }
        println("60,064 places stored in $stored")
        // Each search is timed by its fastest of 10 warm rounds (fastestOf): a single cold search on
        // a shared CI runner can wait for the JIT, the CPU or a collection past the bound.
        val took = fastestOf { assertEquals(30, index.find("bäck")?.size) }
        println("'bäck' in $took")
        assertTrue(took < SEARCH_BOUND, "search took $took at best")
        // A word of every place, and its first letter as the user starts typing it: their nearest
        // places are looked up around the map centre, not among all 60,000.
        for (common in listOf("place", "p")) {
            val tookCommon = fastestOf { assertEquals(30, index.find(common)?.size) }
            println("'$common' in $tookCommon")
            assertTrue(tookCommon < SEARCH_BOUND, "search for '$common' took $tookCommon at best")
        }
        // Without the box, 'place' reads all its places through its word's index, several times the
        // work of the box, so a box that stops being used fails here even where reading them all stays
        // within the bound. The two are timed in turns, so both see the same state of the machine.
        val (throughWord, aroundCentre) =
            JdbcSqliteDriver("jdbc:sqlite:${File(dir, "offline-places.db").path}", Properties()).use { driver ->
                val withoutBox = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined, boxFrom = Long.MAX_VALUE)
                fastestOfEach(
                    { assertEquals(30, withoutBox.find("place")?.size) },
                    { assertEquals(30, index.find("place")?.size) },
                )
            }
        println("'place' through its word's index in $throughWord, around the centre in $aroundCentre")
        assertTrue(aroundCentre * 3 < throughWord, "'place' around the centre took $aroundCentre, through its word's index $throughWord")
        // With the map in view, its places are read too: an upright phone at zoom 14 (1.3 km by 3 km),
        // and one at zoom 11 that shows all of the city, where a common word's places are read around
        // the centre as without a view, not all of them in the view.
        val views =
            listOf(
                GeoBox(west = 8.5329, south = 47.3636, east = 8.5505, north = 47.3902),
                GeoBox(west = 8.40, south = 47.20, east = 8.70, north = 47.55),
            )
        for (view in views) {
            for (word in listOf("bäck", "place", "p")) {
                val tookInView =
                    fastestOf {
                        val found = runBlocking { index.search(word, zurich.copy(view = view)) }.orEmpty()
                        assertTrue(found.size >= 30 && found.take(30).all { view.contains(it.point) }, "'$word': 30 in view first")
                    }
                println("'$word' with $view in $tookInView")
                assertTrue(tookInView < SEARCH_BOUND, "search for '$word' in $view took $tookInView at best")
            }
        }
        // Two words, one a town's: looked up around the map centre and around the town.
        val inTown = fastestOf { assertEquals(30, index.find("bäck ${TOWNS[0]}")?.size) }
        println("'bäck ${TOWNS[0]}' in $inTown")
        assertTrue(inTown < SEARCH_BOUND, "search in a town took $inTown at best")
        // A place page's district and town, by a point among them (a tapped place the tiles have no element of).
        val locality = fastestOf { assertNotNull(index.localityOf(null, GeoPoint(47.36, 8.52), null)) }
        println("a locality in $locality")
        assertTrue(locality < LOCALITY_BOUND, "a locality took $locality at best")
    }

    @Test
    fun categorySearchOnALargeAreaUsesTheTagSideTableAndStaysFast() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "large-category.db").path}", Properties())
        OfflinePlacesDatabase.Schema.create(driver)
        val captured = mutableListOf<Triple<String, Int, (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?>>()
        val capturingDriver =
            object : app.cash.sqldelight.db.SqlDriver by driver {
                override fun <R> executeQuery(
                    identifier: Int?,
                    sql: String,
                    mapper: (app.cash.sqldelight.db.SqlCursor) -> app.cash.sqldelight.db.QueryResult<R>,
                    parameters: Int,
                    binders: (app.cash.sqldelight.db.SqlPreparedStatement.() -> Unit)?,
                ): app.cash.sqldelight.db.QueryResult<R> {
                    if ("place_tag_value" in sql) {
                        captured += Triple(sql, parameters, binders)
                    }
                    return driver.executeQuery(identifier, sql, mapper, parameters, binders)
                }
            }
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        val places =
            (0 until 60_000).asSequence().map { i ->
                val lat = 47.30 + (i % 300) * 0.0005
                val lon = 8.45 + (i / 300) * 0.0008
                when {
                    i % 1200 == 0 -> place("Pharmacy $i", lat, lon, osm = i.toLong() + 1, value = "pharmacy;clinic", category = "Pharmacy")
                    i % 12 == 0 -> place("Bistro $i", lat, lon, osm = i.toLong() + 1, value = "restaurant;cafe", category = "Restaurant")
                    i % 60 == 1 -> place("Station $i", lat, lon, osm = i.toLong() + 1, value = "fuel;car_wash", category = "Petrol station")
                    else -> place("Shop $i", lat, lon, osm = i.toLong() + 1, key = "shop", value = "supermarket", category = "Supermarket")
                }
            }
        val stored = measureTime { index.replace("a", 0, places) }
        val details =
            (1 until 60_000 step 60)
                .filterIndexed { idx, _ -> idx % 5 == 0 }
                .map { i -> ElementDetails(OsmId(OsmType.Node, i.toLong() + 1), mapOf("fuel:lpg" to "yes")) }
        SqlOfflineDetails(driver).replace("a", 100, details)

        val view = GeoBox(west = 8.5329, south = 47.3636, east = 8.5505, north = 47.3902)
        val viewArea = zurich.copy(view = view)
        val rare = fastestOf { assertEquals(30, runBlocking { index.searchCategory(listOf(OsmTag("amenity", "pharmacy")), zurich) }?.size) }
        val common = fastestOf { assertEquals(30, runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), zurich) }?.size) }
        val commonInView =
            fastestOf {
                val found = runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), viewArea) }.orEmpty()
                assertTrue(found.size >= 30 && found.take(30).all { view.contains(it.point) })
            }
        val lpg =
            fastestOf {
                val found =
                    runBlocking {
                        index.searchCategory(
                            listOf(OsmTag("amenity", "fuel")),
                            viewArea,
                            requiredFacts = mapOf("fuel:lpg" to setOf("yes", "only")),
                        )
                    }.orEmpty()
                assertTrue(found.isNotEmpty() && found.all { it.facts["fuel:lpg"] == "yes" })
            }
        println("60k category replace=$stored rare=$rare common=$common commonInView=$commonInView lpg=$lpg")
        assertTrue(rare < SEARCH_BOUND, "rare category took $rare")
        assertTrue(common < SEARCH_BOUND, "common category took $common")
        assertTrue(commonInView < SEARCH_BOUND, "common category in view took $commonInView")
        assertTrue(lpg < SEARCH_BOUND, "required-fact category took $lpg")

        val inspectedIndex = SqlOfflinePlaceIndex(capturingDriver, io = Dispatchers.Unconfined)
        runBlocking {
            inspectedIndex.searchCategory(listOf(OsmTag("amenity", "cafe")), viewArea)
            inspectedIndex.searchCategory(
                listOf(OsmTag("amenity", "fuel")),
                viewArea,
                requiredFacts = mapOf("fuel:lpg" to setOf("yes", "only")),
            )
        }
        assertEquals(4, captured.size, "expected placesByTagIn, placesByTag, placesByTagInWithDetails, placesByTagWithDetails")
        for ((sql, params, binders) in captured) {
            val plan =
                driver
                    .executeQuery(
                        null,
                        "EXPLAIN QUERY PLAN $sql",
                        { c ->
                            app.cash.sqldelight.db.QueryResult
                                .Value(buildList { while (c.next().value) add(c.getString(3).orEmpty()) })
                        },
                        params,
                        binders,
                    ).value
            assertTrue(plan.any { "USING COVERING INDEX place_tag_value_lookup" in it }, "expected place_tag_value_lookup in $plan")
            assertFalse(plan.any { it.startsWith("SCAN ") }, "unexpected full table scan in $plan")
        }
        driver.close()
    }

    @Test
    fun aCommonWordFindsTheSamePlacesAroundTheCentreAsThroughItsIndex() {
        val random = Random(35)
        // At random points (no two places equally far from a centre), every other one a street,
        // "Berg" only in the west, and villages named with the common words too.
        val places =
            (0 until 12_000).asSequence().map { i ->
                val lat = 47.30 + random.nextDouble() * 0.15
                val lon = 8.45 + random.nextDouble() * 0.24
                val name = if (lon < 8.55 && i % 3 == 0) "Berg $i" else "Platz $i"
                when (i % 4) {
                    1 -> place(name, lat, lon, osm = i.toLong() + 1)
                    3 -> place(name, lat, lon, osm = i.toLong() + 1, value = "bus_stop", category = "Bus Stop")
                    else -> place(name, lat, lon, key = "highway", value = "minor", category = "Street")
                }
            }
        val towns =
            (0 until 40).asSequence().map { i ->
                val name = listOf("Berg", "Bergdorf", "Platz", "Stadt", "Street")[i % 5]
                place(
                    name,
                    47.30 + random.nextDouble() * 0.15,
                    8.45 + random.nextDouble() * 0.24,
                    osm = 100_000L + i,
                    key = "place",
                    value = "village",
                    category = null,
                )
            }
        val index = index()
        index.replace("a", 0, places + towns)
        val throughTheWord =
            SqlOfflinePlaceIndex(
                JdbcSqliteDriver("jdbc:sqlite:${File(dir, "offline-places.db").path}", Properties()),
                io = Dispatchers.Unconfined,
                boxFrom = Long.MAX_VALUE,
            )
        // In the middle, at a corner, in the west (Berg) and the east (none), and outside the places.
        val centres =
            listOf(GeoPoint(47.375, 8.57), GeoPoint(47.30, 8.45), GeoPoint(47.40, 8.47), GeoPoint(47.33, 8.67), GeoPoint(47.0, 8.0))
        val words = listOf("s", "st", "street", "b", "berg", "p", "platz", "bus", "stop", "1", "12")
        val queries = listOf("s", "street", "berg", "p", "platz 1", "berg street", "cafe berg", "street bergdorf")
        for (centre in centres) {
            // The nearest few hundred, which the search picks its results from.
            for (word in words) assertEquals(throughTheWord.named(word, centre), index.named(word, centre), "'$word' at $centre")
            // Without a view, with one around the centre (2.6 km by 6 km), and with a wide one (about 45 km by
            // 45 km: all of the city from its middle, none of it from the centre off to its south-west).
            val area = SearchArea(centre, zoom = 13.0, halfDiagonalMeters = 3_300.0)
            val areas =
                listOf(area) +
                    listOf(0.0176 to 0.0266, 0.3 to 0.2).map { (lon, lat) ->
                        area.copy(view = GeoBox(centre.lon - lon, centre.lat - lat, centre.lon + lon, centre.lat + lat))
                    }
            for (query in queries) {
                for (a in areas) {
                    val expected = runBlocking { throughTheWord.search(query, a) }
                    assertTrue(expected.orEmpty().isNotEmpty(), "'$query' finds places")
                    assertEquals(expected, runBlocking { index.search(query, a) }, "'$query' at $centre, view ${a.view}")
                }
            }
        }
    }

    @Test
    fun aBoxCountsOnlyOnceItsCircleHoldsTheNearest() {
        val random = Random(36)
        val centre = GeoPoint(46.5, 7.5)

        fun near(
            distance: ClosedFloatingPointRange<Double>,
            angle: Double,
        ): GeoPoint {
            val d = distance.start + random.nextDouble() * (distance.endInclusive - distance.start)
            return GeoPoint(centre.lat + d * sin(angle), centre.lon + d * cos(angle))
        }
        // Around the centre: 300 within the first box's circle (0.01 degrees), 200 in its corners
        // (outside the circle), and 100 just outside the box on its axes, nearer than the corners.
        // The first box holds 400 of them, but the nearest 400 are the inner 300 and the axes' 100.
        val inner = (0 until 300).map { near(0.0..0.0095, random.nextDouble() * 2 * PI) }
        val corners = (0 until 200).map { i -> near(0.0110..0.0138, PI / 4 + (i % 4) * PI / 2 + (random.nextDouble() - 0.5) * 0.1) }
        val axes = (0 until 100).map { i -> near(0.0101..0.0104, (i % 4) * PI / 2 + (random.nextDouble() - 0.5) * 0.02) }
        // And so many elsewhere that the word is common.
        val elsewhere = (0 until 5_000).map { GeoPoint(46.0 + random.nextDouble() * 0.2, 7.0 + random.nextDouble() * 0.2) }
        val index = index()
        index.replace(
            "a",
            0,
            (inner + corners + axes + elsewhere).asSequence().mapIndexed { i, point ->
                place("Gasse $i", point.lat, point.lon, key = "highway", value = "minor", category = "Street")
            },
        )
        val throughTheWord =
            SqlOfflinePlaceIndex(
                JdbcSqliteDriver("jdbc:sqlite:${File(dir, "offline-places.db").path}", Properties()),
                io = Dispatchers.Unconfined,
                boxFrom = Long.MAX_VALUE,
            )
        val nearest = index.named("gasse", centre)
        assertEquals(throughTheWord.named("gasse", centre), nearest)
        assertTrue(axes.all { a -> nearest.any { it.point == a } }, "the places on the axes are among the nearest")
    }

    @Test
    fun readsThePlacesOfAnAreaFromMapLibresDatabase() {
        val maplibre = mapLibreDatabase()
        val tiles = MapLibreTiles(maplibre, ::inflateZlibOrGzip)
        val places = tiles.places("area-1")!!.toList()
        // Newest tiles first; each tile once although both styles link it; zoom 13 tiles left out;
        // the release before's tile at the same place left out ("Geschlossen" closed since), the
        // tile of another source kept.
        assertEquals(listOf("Wald", "Café Rosa", "Beck"), places.map { it.name })
        assertEquals(listOf("Fremd"), tiles.places("area-2")!!.map { it.name }.toList())
        assertNull(tiles.places("area-3"))
    }

    @Test
    fun aTileThatUnpacksToTooMuchIsSkippedAndTheOthersCount() {
        // Places of a readable tile, followed by a field of zeros the decoder would skip: only its size is wrong.
        fun padded(
            name: String,
            size: Int,
        ): ByteArray {
            val tile = cafes(name)
            val field = byteArrayOf(0x7a) + varint(size)
            return tile + field + ByteArray(size)
        }
        val limit = PmtilesArchive.MAX_TILE_BYTES
        val maplibre = mapLibreDatabase()
        val large = padded("Gross", limit / 2)
        val bomb = padded("Bombe", limit)

        fun replace(
            id: Long,
            data: ByteArray,
            compressed: Boolean,
        ) = maplibre.execute(null, "UPDATE tiles SET data = ?, compressed = ? WHERE id = ?", 3) {
            bindBytes(0, data)
            bindLong(1, if (compressed) 1 else 0)
            bindLong(2, id)
        }

        fun names() = MapLibreTiles(maplibre, ::inflateZlibOrGzip).places("area-1")!!.map { it.name }.toList()
        replace(2, zlib(large), compressed = true)
        assertEquals(listOf("Wald", "Gross"), names())
        // Compressed by MapLibre, sent gzipped, and both.
        replace(2, zlib(bomb), compressed = true)
        assertEquals(listOf("Wald"), names())
        replace(2, gzip(bomb), compressed = false)
        assertEquals(listOf("Wald"), names())
        replace(2, zlib(gzip(bomb)), compressed = true)
        assertEquals(listOf("Wald"), names())
    }

    @Test
    fun anotherLayoutOfMapLibresDatabaseIsNotRead() {
        val maplibre = mapLibreDatabase(version = 7)
        assertFailsWith<MapLibreTiles.UnknownLayout> { MapLibreTiles(maplibre, ::inflateZlibOrGzip).places("area-1") }
    }

    @Test
    fun theDatabaseIsCopiedOnlyWhileNoWriteRuns() {
        val database = File(dir, "maplibre.db").apply { writeBytes(ByteArray(10_000) { it.toByte() }) }
        val copy = File(dir, "copy.db")
        assertTrue(copyUnchanged(database, copy))
        assertTrue(database.readBytes().contentEquals(copy.readBytes()))
        val journal = File(dir, "maplibre.db-journal").apply { writeBytes(byteArrayOf(1)) }
        assertFalse(copyUnchanged(database, copy))
        journal.delete()
        assertFalse(copyUnchanged(File(dir, "missing.db"), copy))
    }

    @Test
    fun aCopyDuringAWriteOrWithoutRoomDoesNotCount() {
        val database = File(dir, "maplibre.db").apply { writeBytes(ByteArray(10_000) { it.toByte() }) }
        val copy = File(dir, "copy.db")
        // A write that grows the file while it is copied.
        assertFalse(
            copyUnchanged(database, copy, copyFile = { from, to ->
                from.copyTo(to, overwrite = true)
                from.appendBytes(ByteArray(4_096))
            }),
        )
        // A write that keeps the size and the time but raises SQLite's change counter.
        assertFalse(
            copyUnchanged(database, copy, copyFile = { from, to ->
                from.copyTo(to, overwrite = true)
                val time = Files.getLastModifiedTime(from.toPath())
                RandomAccessFile(from, "rw").use {
                    it.seek(24)
                    it.write(byteArrayOf(9, 9, 9, 9))
                }
                Files.setLastModifiedTime(from.toPath(), time)
            }),
        )
        // Room for the copy and as much again for what SQLite may need to open it.
        val size = database.length()
        assertFalse(copyUnchanged(database, copy, usableSpace = { 2 * size - 1 }))
        assertTrue(copyUnchanged(database, copy, usableSpace = { 2 * size }))
    }

    @Test
    fun theCopyIsReadDeletedAndRefusedWhenEmpty() =
        runBlocking {
            mapLibreDatabase().close()
            val copy = File(dir, "copy.db")
            val copies =
                MapLibreDatabaseCopy(
                    database = File(dir, "maplibre.db"),
                    copy = copy,
                    openCopy = { JdbcSqliteDriver("jdbc:sqlite:${it.path}", Properties(), MapLibreLayout) },
                    io = Dispatchers.Unconfined,
                )
            // Left by a process that died during a read: it does not meet the new copy.
            copy.writeBytes(byteArrayOf(1, 2, 3))
            File(dir, "copy.db-journal").writeBytes(byteArrayOf(1))
            assertEquals(listOf("Fremd"), copies.open { tiles -> tiles.places("area-2")!!.map { it.name }.toList() })
            assertEquals(listOf("maplibre.db"), dir.list()!!.sorted())

            // A database MapLibre has not laid out yet is not laid out here either.
            File(dir, "maplibre.db").delete()
            mapLibreDatabase(version = 0).close()
            assertFailsWith<MapLibreTiles.UnknownLayout> { copies.open { it.places("area-1") } }
            assertEquals(listOf("maplibre.db"), dir.list()!!.sorted())
        }

    /**
     * MapLibre's offline database (schema version 6, as offline_schema.sql in MapLibre Native): two
     * styles of area-1 sharing their tiles, one tile of the release before at the same place, one
     * of another source, a damaged one, a tile of area-2.
     */
    private fun mapLibreDatabase(version: Int = 6): JdbcSqliteDriver {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "maplibre.db").path}", Properties())
        listOf(
            "CREATE TABLE regions (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, definition TEXT NOT NULL, description BLOB)",
            "CREATE TABLE tiles (id INTEGER NOT NULL PRIMARY KEY AUTOINCREMENT, url_template TEXT NOT NULL, " +
                "pixel_ratio INTEGER NOT NULL, z INTEGER NOT NULL, x INTEGER NOT NULL, y INTEGER NOT NULL, " +
                "expires INTEGER, modified INTEGER, etag TEXT, data BLOB, " +
                "compressed INTEGER NOT NULL DEFAULT 0, accessed INTEGER NOT NULL, must_revalidate INTEGER NOT NULL DEFAULT 0, " +
                "UNIQUE (url_template, pixel_ratio, z, x, y))",
            "CREATE TABLE region_tiles (region_id INTEGER NOT NULL REFERENCES regions(id) ON DELETE CASCADE, " +
                "tile_id INTEGER NOT NULL REFERENCES tiles(id), UNIQUE (region_id, tile_id))",
            "PRAGMA user_version = $version",
        ).forEach { driver.execute(null, it, 0) }

        fun region(
            id: Long,
            area: String,
        ) = driver.execute(null, "INSERT INTO regions (id, definition, description) VALUES (?, '{}', ?)", 2) {
            bindLong(0, id)
            bindBytes(1, PackMetadata(area, "Map", 0, 8.5, 47.3, 8.6, 47.4).encode())
        }

        fun tile(
            id: Long,
            z: Long,
            data: ByteArray,
            compressed: Boolean,
            vararg regions: Long,
            source: String = "planet/20251119_001001_pt",
            x: Long = 8580,
        ) {
            driver.execute(
                null,
                "INSERT INTO tiles (id, url_template, pixel_ratio, z, x, y, data, compressed, accessed) " +
                    "VALUES (?, ?, 1, ?, ?, 5737, ?, ?, 0)",
                6,
            ) {
                bindLong(0, id)
                bindString(1, "https://tiles.example/$source/{z}/{x}/{y}.pbf")
                bindLong(2, z)
                bindLong(3, x)
                bindBytes(4, data)
                bindLong(5, if (compressed) 1 else 0)
            }
            regions.forEach { region ->
                driver.execute(null, "INSERT INTO region_tiles (region_id, tile_id) VALUES (?, ?)", 2) {
                    bindLong(0, region)
                    bindLong(1, id)
                }
            }
        }
        region(1, "area-1")
        region(2, "area-1")
        region(3, "area-2")
        // A tile MapLibre compressed, one the server sent gzipped, one stored as it came.
        tile(1, 14, cafes("Geschlossen", "Beck"), compressed = false, 1, 2, source = "planet/20251112_001001_pt")
        tile(2, 14, zlib(cafes("Café Rosa", "Beck")), compressed = true, 1, 2)
        tile(3, 13, cafes("Zoom 13"), compressed = false, 1, 2)
        tile(4, 14, cafes("Fremd"), compressed = false, 3, x = 9000)
        tile(5, 14, byteArrayOf(1, 2, 3), compressed = false, 1, x = 8581)
        tile(6, 14, gzip(cafes("Wald")), compressed = false, 1, source = "landcover")
        return driver
    }

    private fun cafes(vararg names: String): ByteArray =
        vectorTile(
            mapOf(
                "poi" to
                    names.mapIndexed { i, name ->
                        TestFeature(
                            10L * (i + 1) + 1,
                            mapOf("name" to name, "class" to "cafe", "subclass" to "cafe"),
                            listOf(100 * (i + 1) to 100),
                        )
                    },
            ),
        )

    private fun varint(value: Int): ByteArray {
        val out = ByteArrayOutputStream()
        var rest = value
        while (rest >= 0x80) {
            out.write(rest and 0x7f or 0x80)
            rest = rest ushr 7
        }
        out.write(rest)
        return out.toByteArray()
    }

    private fun zlib(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                DeflaterOutputStream(out).use {
                    it.write(bytes)
                }
            }.toByteArray()

    private fun gzip(bytes: ByteArray): ByteArray =
        ByteArrayOutputStream()
            .also { out ->
                GZIPOutputStream(out).use {
                    it.write(bytes)
                }
            }.toByteArray()

    private companion object {
        val WORDS = listOf("Bäckerei", "Café", "Apotheke", "Kiosk", "Metzgerei", "Bar")
        val TOWNS = listOf("Uster", "Wetzikon", "Dübendorf", "Wallisellen", "Kloten", "Bülach", "Horgen", "Thalwil")

        /** An offline search's time on the test city, as README.md gives it. */
        val SEARCH_BOUND = 100.milliseconds

        /** Looking up the district and town a place page names, by a point among them. */
        val LOCALITY_BOUND = 50.milliseconds
    }

    @Test
    fun corruptPlaceCoordinatesAndNonPositiveOsmIdsAreSkippedAcrossSearchAndLocalityReads() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "corrupt-places.db").path}", Properties())
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        index.replace(
            "zh",
            1,
            sequenceOf(
                place("Café Valid", 47.3769, 8.5417, osm = 1),
                place("Zürich", 47.3770, 8.5420, osm = 2, key = "place", value = "city", category = "City"),
            ),
        )
        driver.execute(
            null,
            "INSERT INTO place(area, name, osm_type, osm_id, tag_key, tag_value, category, lat, lon) VALUES " +
                "('zh', 'Café Bad Lat', 'Node', 0, 'amenity', 'cafe', 'Café', 999.0, 8.5417)," +
                "('zh', 'Corrupt City', 'Node', 99, 'place', 'city', 'City', 47.3771, 999.0)",
            0,
        )
        driver.execute(null, "INSERT INTO word(word, place) SELECT 'cafe', id FROM place WHERE name = 'Café Bad Lat'", 0)
        driver.execute(
            null,
            "INSERT INTO details_area VALUES ('zh', 100, 1); " +
                "INSERT INTO details VALUES ('zh', 'Node', 0, '{\"fuel:lpg\":\"yes\"}')",
            0,
        )
        val wide = GeoBox(west = -180.0, south = -90.0, east = 180.0, north = 1000.0)
        val wideArea = SearchArea(GeoPoint(47.3769, 8.5417), zoom = 14.0, halfDiagonalMeters = 3_000.0, view = wide)
        assertEquals(listOf("Café Valid"), runBlocking { index.search("cafe", wideArea) }?.map { it.name })
        val categoryMatches = runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), wideArea) }
        assertEquals(listOf("Café Valid"), categoryMatches?.map { it.name })
        assertEquals(
            emptyList(),
            runBlocking {
                index.searchCategory(
                    listOf(OsmTag("amenity", "cafe")),
                    wideArea,
                    requiredFacts = mapOf("fuel:lpg" to setOf("yes")),
                )
            },
        )
        assertEquals("Zürich", index.localityOf(null, GeoPoint(47.3769, 8.5417), null))
    }

    @Test
    fun localityAndWordOrderWorkAcrossTheAntimeridian() {
        val index = index()
        // City on one side of ±180°, street and pin just across on the other side; plus 450 distant
        // cafés on the same hemisphere as the search centre so LIMIT 400 drops -179.99° if lon is unwrapped.
        val distractors =
            (0 until 450).map { i ->
                place("Café Fiji $i", -16.79, 178.5 + i * 0.001, osm = 100L + i)
            }
        val datelineCafe = place("Café Dateline", -16.7900, -179.9980, osm = 900L)
        val street = place("Coastal Road", -16.7900, 179.9990, key = "highway", value = "minor", category = "Street")
        val town = place("Somosomo", -16.7900, 179.9850, osm = 901L, key = "place", value = "town", category = null)
        index.replace("fiji", 1, (distractors + datelineCafe + street + town).asSequence())

        assertEquals("Somosomo", index.localityOf(null, GeoPoint(-16.7900, -179.9985), null))
        val area = SearchArea(GeoPoint(-16.7900, 179.9950), zoom = 14.0, halfDiagonalMeters = 3_000.0)
        val hits = runBlocking { index.search("dateline", area) }.orEmpty()
        assertEquals(listOf("Café Dateline"), hits.map { it.name })
        val nearestCafes = runBlocking { index.search("cafe", area) }.orEmpty()
        assertEquals("Café Dateline", nearestCafes.firstOrNull()?.name)
        val categoryHits = runBlocking { index.searchCategory(listOf(OsmTag("amenity", "cafe")), area) }.orEmpty()
        assertEquals("Café Dateline", categoryHits.firstOrNull()?.name)
    }

    @Test
    fun blankRuleValuesMatchBetweenOverpassAndRealOfflineIndexAndRegionFile() {
        val zurich = GeoPoint(47.3769, 8.5417)
        val box = GeoBox(west = 8.530, south = 47.370, east = 8.560, north = 47.390)
        val area = SearchArea(zurich, zoom = 14.0, halfDiagonalMeters = 2_000.0, view = box)

        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "blank-rules.db").path}", Properties())
        OfflinePlacesDatabase.Schema.create(driver)
        val index = SqlOfflinePlaceIndex(driver, io = Dispatchers.Unconfined)
        index.replace(
            "zh",
            0,
            sequenceOf(
                place("Lpg Yes", 47.3770, 8.5420, osm = 1, key = "amenity", value = "fuel", category = "Petrol station"),
                place("Lpg Blank", 47.3771, 8.5421, osm = 2, key = "amenity", value = "fuel", category = "Petrol station"),
                place("Lpg None", 47.3772, 8.5422, osm = 3, key = "amenity", value = "fuel", category = "Petrol station"),
                place("Free Van Park", 47.3773, 8.5423, osm = 4, key = "amenity", value = "parking", category = "Parking"),
                place("Paid Van Park", 47.3774, 8.5424, osm = 5, key = "amenity", value = "parking", category = "Parking"),
                place("Plain Park", 47.3775, 8.5425, osm = 6, key = "amenity", value = "parking", category = "Parking"),
            ),
        )
        SqlOfflineDetails(driver).replace(
            "zh",
            1,
            listOf(
                ElementDetails(OsmId(OsmType.Node, 1), mapOf("fuel:lpg" to "yes")),
                ElementDetails(OsmId(OsmType.Node, 2), mapOf("fuel:lpg" to "")),
                ElementDetails(OsmId(OsmType.Node, 4), mapOf("motorhome" to "yes")),
                ElementDetails(OsmId(OsmType.Node, 5), mapOf("motorhome" to "yes", "fee" to "yes")),
            ),
        )

        val regionPath = File(dir, "blank-rules.search.db")
        DriverManager.getConnection("jdbc:sqlite:${regionPath.path}").use { db ->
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
                    "INSERT INTO meta VALUES ('west','85300000'),('south','473700000'),('east','85600000'),('north','473900000')",
                    "INSERT INTO kind VALUES (1,'amenity','fuel',0,3),(2,'amenity','parking',0,3)",
                    "INSERT INTO cell VALUES (919403438, 1, 6)",
                    "INSERT INTO place VALUES " +
                        "(1,'Lpg Yes',NULL,0,1,1,473770000,85420000,NULL,NULL,NULL,NULL)," +
                        "(2,'Lpg Blank',NULL,0,2,1,473771000,85421000,NULL,NULL,NULL,NULL)," +
                        "(3,'Lpg None',NULL,0,3,1,473772000,85422000,NULL,NULL,NULL,NULL)," +
                        "(4,'Free Van Park',NULL,0,4,2,473773000,85423000,NULL,NULL,NULL,NULL)," +
                        "(5,'Paid Van Park',NULL,0,5,2,473774000,85424000,NULL,NULL,NULL,NULL)," +
                        "(6,'Plain Park',NULL,0,6,2,473775000,85425000,NULL,NULL,NULL,NULL)",
                    "INSERT INTO details VALUES " +
                        "(1,0,'{\"fuel:lpg\":\"yes\"}')," +
                        "(2,0,'{\"fuel:lpg\":\"\"}')," +
                        "(4,0,'{\"motorhome\":\"yes\"}')," +
                        "(5,0,'{\"motorhome\":\"yes\",\"fee\":\"yes\"}')",
                ).forEach(st::execute)
            }
        }
        val regionFile = RegionSearchFile.open(JdbcSqliteReader(regionPath.toOkioPath()))
        val regionSearch =
            object : OfflinePlaceSearch {
                override suspend fun search(
                    query: String,
                    area: SearchArea,
                ): List<OfflinePlace> = emptyList()

                override suspend fun searchCategory(
                    tags: List<OsmTag>,
                    area: SearchArea,
                    requiredFacts: Map<String, Set<String>>,
                ): List<OfflinePlace> = regionFile.placesByTags(tags, area, requiredFacts)
            }
        try {
            val lpgWithBlank =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "fuel")),
                    kind = PlaceKind.Fuel,
                    requiredFacts = mapOf(" Fuel:LPG " to setOf(" YES ", " ")),
                )
            val lpgQuery = overpassCategoryQuery(lpgWithBlank, box, zurich)
            assertTrue("[\"fuel:lpg\"=\"yes\"]" in lpgQuery, lpgQuery)
            assertTrue("(|" !in lpgQuery && "\"\"" !in lpgQuery, lpgQuery)
            val lpgExtras = extraDetailKeysFor(lpgWithBlank)
            val lpgCsv =
                listOf(
                    (listOf("probe", "0", "0", "0", "10") + List(7 + 1 + lpgExtras.size) { "" }).joinToString("\t"),
                    (
                        listOf("node", "1", "47.3770", "8.5420", "Lpg Yes") +
                            List(7) { "" } +
                            listOf("fuel") +
                            lpgExtras.map { if (it == "fuel:lpg") "yes" else "" }
                    ).joinToString("\t"),
                    (
                        listOf("node", "2", "47.3771", "8.5421", "Lpg Blank") +
                            List(7) { "" } +
                            listOf("fuel") +
                            lpgExtras.map { "" }
                    ).joinToString("\t"),
                    (
                        listOf("node", "3", "47.3772", "8.5422", "Lpg None") +
                            List(7) { "" } +
                            listOf("fuel") +
                            lpgExtras.map { "" }
                    ).joinToString("\t"),
                    (listOf("end", "0", "0", "0") + List(8 + 1 + lpgExtras.size) { "" }).joinToString("\t"),
                ).joinToString("\n")
            val expectedLpg = listOf("Lpg Yes")
            assertEquals(
                expectedLpg,
                assertNotNull(parseOverpassCategory(lpgCsv, lpgWithBlank, zurich)).places.map { it.name },
            )
            assertEquals(
                expectedLpg,
                runBlocking { index.searchCategoryByRules(lpgWithBlank, area) }?.map { it.name },
            )
            assertEquals(
                expectedLpg,
                runBlocking { regionSearch.searchCategoryByRules(lpgWithBlank, area) }?.map { it.name },
            )

            val lpgOnlyBlank =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "fuel")),
                    kind = PlaceKind.Fuel,
                    requiredFacts = mapOf("fuel:lpg" to setOf(" ")),
                )
            val lpgOnlyBlankQuery = overpassCategoryQuery(lpgOnlyBlank, box, zurich)
            assertTrue("nwr[" !in lpgOnlyBlankQuery, lpgOnlyBlankQuery)
            assertEquals(
                emptyList(),
                runBlocking { index.searchCategoryByRules(lpgOnlyBlank, area) }?.map { it.name },
            )
            assertEquals(
                emptyList(),
                runBlocking { regionSearch.searchCategoryByRules(lpgOnlyBlank, area) }?.map { it.name },
            )
            assertEquals(
                emptyList(),
                assertNotNull(parseOverpassCategory(lpgCsv, lpgOnlyBlank, zurich)).places.map { it.name },
            )

            val parkingWithBlanks =
                SearchCategory(
                    tags = listOf(OsmTag("amenity", "parking")),
                    kind = PlaceKind.Parking,
                    tagFacts =
                        mapOf(
                            OsmTag("amenity", "parking") to
                                TagFacts(
                                    required = mapOf(" Motorhome " to setOf(" Yes ", " ")),
                                    refused = mapOf(" Fee " to setOf(" YES ", " "), " Lit " to setOf(" ")),
                                ),
                        ),
                )
            val parkingQuery = overpassCategoryQuery(parkingWithBlanks, box, zurich)
            assertTrue("[\"motorhome\"~\"^(yes)$\",i]" in parkingQuery, parkingQuery)
            assertTrue("[\"fee\"!~\"^(yes)$\",i]" in parkingQuery, parkingQuery)
            assertTrue("[\"lit\"" !in parkingQuery && "(|" !in parkingQuery, parkingQuery)
            assertEquals(
                listOf("Free Van Park"),
                runBlocking { index.searchCategoryByRules(parkingWithBlanks, area) }
                    ?.filter { parkingWithBlanks.admits(it.key, it.value, it.facts) }
                    ?.map { it.name },
            )
            assertEquals(
                listOf("Free Van Park"),
                runBlocking { regionSearch.searchCategoryByRules(parkingWithBlanks, area) }
                    ?.filter { parkingWithBlanks.admits(it.key, it.value, it.facts) }
                    ?.map { it.name },
            )
        } finally {
            regionFile.close()
            driver.close()
        }
    }
}
