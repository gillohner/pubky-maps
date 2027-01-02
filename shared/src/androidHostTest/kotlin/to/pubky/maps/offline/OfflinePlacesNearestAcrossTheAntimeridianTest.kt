package to.pubky.maps.offline

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import to.pubky.maps.offline.db.OfflinePlacesDatabase
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/**
 * Each query of `OfflinePlaces.sq` that lists places nearest a point first measures the longitude
 * the short way round: from 179.999° a place at -179.999° (0.002° east, about 200 m) comes before
 * one at 179.0° (about 100 km west). Without the wrap the first lies almost 360° away and goes last.
 * The far one is stored first, so a query that ranked by storage order alone would fail too.
 */
class OfflinePlacesNearestAcrossTheAntimeridianTest {
    private val driver = JdbcSqliteDriver(JdbcSqliteDriver.IN_MEMORY, Properties())
    private val queries = OfflinePlacesDatabase(driver).offlinePlacesQueries

    init {
        OfflinePlacesDatabase.Schema.create(driver)
    }

    @AfterTest
    fun close() = driver.close()

    private fun put(
        name: String,
        osm: Long,
        key: String,
        value: String,
        lon: Double,
        word: String,
    ) {
        queries.insertPlace("fiji", name, "Node", osm, key, value, null, LAT, lon, null)
        val placeId = queries.lastPlaceId().executeAsOne()
        queries.insertWord(word, placeId)
        queries.insertPlaceTag(key, value, placeId)
        if (key == "amenity") queries.insertDetails("fiji", "Node", osm, """{"internet_access":"wlan"}""")
    }

    @Test
    fun everyNearestFirstQueryMeasuresLongitudeTheShortWayRound() {
        put("Café beside", 1, "amenity", "cafe", BESIDE, "kiosk")
        put("Café across", 2, "amenity", "cafe", ACROSS, "kiosk")
        put("Town beside", 3, "place", "town", BESIDE, "sava")
        put("Town across", 4, "place", "town", ACROSS, "sava")
        val cafes = listOf("Café across", "Café beside")
        val towns = listOf("Town across", "Town beside")
        // Callers never pass a box across 180° (splitViewBoxes cuts it there, and a view across it is
        // null); this one holds both sides, so only the order is tested.
        val s = LAT - 1
        val n = LAT + 1
        val w = -180.0
        val e = 180.0
        val any = "%internet_access%"
        val none = "__none__"
        val read: Map<String, () -> List<String>> =
            mapOf(
                "labelsWithWord" to { queries.labelsWithWord("sava", LAT, AT, 2).executeAsList().map { it.name } },
                "withWordFrom" to { queries.withWordFrom("kio", "kip", LAT, AT, 2).executeAsList().map { it.name } },
                "withWord" to { queries.withWord("kiosk", LAT, AT, 2).executeAsList().map { it.name } },
                "withWordFromIn" to
                    { queries.withWordFromIn(s, n, w, e, "kio", "kip", LAT, AT, 2).executeAsList().map { it.name } },
                "withWordFromWithin" to
                    { queries.withWordFromWithin("kio", "kip", s, n, w, e, LAT, AT, 2).executeAsList().map { it.name } },
                "withWordIn" to { queries.withWordIn(s, n, w, e, "kiosk", LAT, AT, 2).executeAsList().map { it.name } },
                "placesByTag" to { queries.placesByTag("amenity", "cafe", LAT, AT, 2).executeAsList().map { it.name } },
                "placesByTagIn" to
                    { queries.placesByTagIn("amenity", "cafe", s, n, w, e, LAT, AT, 2).executeAsList().map { it.name } },
                "placesByTagWithDetails" to
                    { queries.placesByTagWithDetails("amenity", "cafe", any, none, LAT, AT, 2).executeAsList().map { it.name } },
                "placesByTagInWithDetails" to {
                    queries
                        .placesByTagInWithDetails("amenity", "cafe", s, n, w, e, any, none, LAT, AT, 2)
                        .executeAsList()
                        .map { it.name }
                },
            )
        // Every query read, so a failure names all those in the wrong order at once.
        val wrong =
            read.mapValues { (_, names) -> names() }.filter { (query, names) ->
                names != if (query == "labelsWithWord") towns else cafes
            }
        assertEquals(emptyMap(), wrong)
    }

    private companion object {
        const val LAT = -16.79
        const val AT = 179.999
        const val ACROSS = -179.999
        const val BESIDE = 179.0
    }
}
