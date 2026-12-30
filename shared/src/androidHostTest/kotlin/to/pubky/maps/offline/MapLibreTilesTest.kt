package to.pubky.maps.offline

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.file.Files
import java.util.Properties
import java.util.zip.Deflater
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

class MapLibreTilesTest {
    private val dir = Files.createTempDirectory("maplibre-tiles-test").toFile()
    private val drivers = mutableListOf<JdbcSqliteDriver>()

    @AfterTest
    fun cleanUp() {
        drivers.forEach { runCatching { it.close() } }
        dir.deleteRecursively()
    }

    @Test
    fun corruptNullColumnsInLinkedOrStoredTilesAreSkippedAndValidTilesStillIndex() {
        val db = corruptibleDatabase()
        val validBytes = tileData("Valid Café", 11L)
        val skippedBytes = tileData("Skipped Tile", 21L)
        val url = "https://tiles.example/planet/1/{z}/{x}/{y}.pbf"

        insertRegion(db, id = 1L, area = "area-1")
        insertTile(db, id = 1L, url = url, z = 14L, x = 8580L, y = 5737L, data = validBytes, regionId = 1L)
        insertTile(db, id = 2L, url = null, z = 14L, x = 8581L, y = 5737L, data = skippedBytes, regionId = 1L)
        insertTile(db, id = 3L, url = url, z = 14L, x = null, y = 5737L, data = skippedBytes, regionId = 1L)
        insertTile(db, id = 4L, url = url, z = null, x = 8582L, y = 5737L, data = skippedBytes, regionId = 1L)
        insertTile(db, id = 5L, url = url, z = 14L, x = 8583L, y = null, data = skippedBytes, regionId = 1L)

        val reader = MapLibreTiles(db, ::inflateZlibOrGzip)
        val names = reader.places("area-1")!!.map { it.name }.toList()
        assertEquals(listOf("Valid Café"), names)
        assertEquals(emptyList(), reader.placesOfStoredTile(3L))
        assertEquals(emptyList(), reader.placesOfStoredTile(4L))
        assertEquals(emptyList(), reader.placesOfStoredTile(5L))
    }

    @Test
    fun outOfRangeTileCoordinatesInStoredTilesAreSkippedWithoutTruncation() {
        val db = corruptibleDatabase()
        val validBytes = tileData("Valid Café", 11L)
        val skippedBytes = tileData("Out Of Range", 41L)
        val url = "https://tiles.example/planet/1/{z}/{x}/{y}.pbf"

        insertRegion(db, id = 1L, area = "area-1")
        insertTile(db, id = 1L, url = url, z = 14L, x = 8580L, y = 5737L, data = validBytes, regionId = 1L)
        // (1L shl 32) + 8580 truncates to 8580 if converted via Long.toInt() without range checking.
        insertTile(db, id = 2L, url = url, z = 14L, x = (1L shl 32) + 8580L, y = 5737L, data = skippedBytes, regionId = 1L)
        insertTile(db, id = 3L, url = url, z = 14L, x = 1L shl 14, y = 5737L, data = skippedBytes, regionId = 1L)
        insertTile(db, id = 4L, url = url, z = 14L, x = 8580L, y = -1L, data = skippedBytes, regionId = 1L)
        insertTile(db, id = 5L, url = url, z = 25L, x = 0L, y = 0L, data = skippedBytes, regionId = 1L)

        val reader = MapLibreTiles(db, ::inflateZlibOrGzip)
        val names = reader.places("area-1")!!.map { it.name }.toList()
        assertEquals(listOf("Valid Café"), names)
        assertEquals(emptyList(), reader.placesOfStoredTile(2L))
        assertEquals(emptyList(), reader.placesOfStoredTile(3L))
        assertEquals(emptyList(), reader.placesOfStoredTile(4L))
        assertEquals(emptyList(), reader.placesOfStoredTile(5L))
    }

    private fun tileData(
        name: String,
        id: Long,
    ): ByteArray {
        val props = mapOf("name" to name, "class" to "cafe", "subclass" to "cafe")
        return zlib(vectorTile(mapOf("poi" to listOf(TestFeature(id, props, listOf(2048 to 2048))))))
    }

    private fun corruptibleDatabase(): JdbcSqliteDriver {
        val dbFile = File(dir, "maplibre-${drivers.size}.db")
        val driver = JdbcSqliteDriver("jdbc:sqlite:${dbFile.path}", Properties())
        drivers += driver
        listOf(
            "CREATE TABLE regions (id INTEGER PRIMARY KEY AUTOINCREMENT, definition TEXT, description BLOB)",
            "CREATE TABLE tiles (id INTEGER PRIMARY KEY AUTOINCREMENT, url_template TEXT, " +
                "pixel_ratio INTEGER, z INTEGER, x INTEGER, y INTEGER, " +
                "expires INTEGER, modified INTEGER, etag TEXT, data BLOB, " +
                "compressed INTEGER DEFAULT 0, accessed INTEGER, must_revalidate INTEGER DEFAULT 0)",
            "CREATE TABLE region_tiles (region_id INTEGER, tile_id INTEGER)",
            "PRAGMA user_version = 6",
        ).forEach { driver.execute(null, it, 0) }
        return driver
    }

    private fun insertRegion(
        db: JdbcSqliteDriver,
        id: Long,
        area: String,
    ) {
        db.execute(null, "INSERT INTO regions (id, definition, description) VALUES (?, '{}', ?)", 2) {
            bindLong(0, id)
            bindBytes(1, PackMetadata(area, "Map", 0, 8.5, 47.3, 8.6, 47.4).encode())
        }
    }

    private fun insertTile(
        db: JdbcSqliteDriver,
        id: Long,
        url: String?,
        z: Long?,
        x: Long?,
        y: Long?,
        data: ByteArray,
        regionId: Long,
    ) {
        db.execute(
            null,
            "INSERT INTO tiles (id, url_template, pixel_ratio, z, x, y, data, compressed, accessed) " +
                "VALUES (?, ?, 1, ?, ?, ?, ?, 1, 0)",
            6,
        ) {
            bindLong(0, id)
            bindString(1, url)
            bindLong(2, z)
            bindLong(3, x)
            bindLong(4, y)
            bindBytes(5, data)
        }
        db.execute(null, "INSERT INTO region_tiles (region_id, tile_id) VALUES (?, ?)", 2) {
            bindLong(0, regionId)
            bindLong(1, id)
        }
    }

    private fun zlib(bytes: ByteArray): ByteArray {
        val deflater = Deflater()
        deflater.setInput(bytes)
        deflater.finish()
        val out = ByteArrayOutputStream()
        val buffer = ByteArray(1024)
        while (!deflater.finished()) out.write(buffer, 0, deflater.deflate(buffer))
        deflater.end()
        return out.toByteArray()
    }
}
