package to.pubky.maps.android

import okio.Path.Companion.toOkioPath
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import to.pubky.maps.offline.regions.AndroidSqliteReader
import java.io.File
import java.nio.file.Files
import java.security.MessageDigest

/**
 * A region's search file read with Android's SQLite, as the app reads it on a phone
 * ([AndroidSqliteReader]): the made-up region of the pipeline's tests, the file the shared tests
 * read with this machine's SQLite.
 */
@RunWith(RobolectricTestRunner::class)
class RegionSearchFileOnAndroidTest {
    private val dir: File = Files.createTempDirectory("region-search-android").toFile()
    private val file = File("../shared/src/commonTest/fixtures/regions-search/seldwyla.search.db").copyTo(File(dir, "seldwyla.search.db"))
    private val before = sha256(file)
    private val reader = AndroidSqliteReader(file.toOkioPath())

    @After
    fun cleanUp() {
        runCatching { reader.close() }
        dir.deleteRecursively()
    }

    private fun sha256(file: File): String =
        MessageDigest.getInstance("SHA-256").digest(file.readBytes()).joinToString("") {
            "%02x".format(it)
        }

    @Test
    fun theFileSaysWhatItIs() {
        assertEquals(listOf(0x504D5253L), reader.query("PRAGMA application_id") { it.long(0) })
        assertEquals(listOf(1L), reader.query("PRAGMA user_version") { it.long(0) })
        assertEquals(listOf("seldwyla"), reader.query("SELECT value FROM meta WHERE key = ?", listOf("region")) { it.text(0) })
    }

    @Test
    fun numbersAndTextsAreBoundAsWhatTheyAre() {
        // A number bound as a text would not equal the number in a column without a type of its own.
        assertEquals(listOf(1L), reader.query("SELECT ? = 10", listOf(10L)) { it.long(0) })
        assertEquals(listOf(0L), reader.query("SELECT ? = 10", listOf("10")) { it.long(0) })
        assertEquals(listOf(1L), reader.query("SELECT ? IS NULL", listOf(null)) { it.long(0) })
        assertEquals(
            listOf("Café Zürcher Stübli"),
            reader.query("SELECT name FROM place WHERE osm_id = ? AND osm_type = ?", listOf(10L, 0)) { it.text(0) },
        )
        // The words that start with "stub", as a search asks for them: a range of texts.
        assertEquals(
            listOf("stubli"),
            reader.query("SELECT word FROM term WHERE word >= ? AND word < ?", listOf("stub", "stuc")) { it.text(0) },
        )
        assertThrows(IllegalArgumentException::class.java) { reader.query("SELECT ?", listOf(1.5)) { it.long(0) } }
    }

    @Test
    fun nullsAndPackedRowsAreReadAsTheyAre() {
        val town = reader.query("SELECT locality, alt FROM place WHERE osm_id = 1 AND osm_type = 0") { it.long(0) to it.text(1) }.single()
        assertNull("a town lies in no town", town.first)
        assertEquals("seldvile seldwyl town", town.second)
        val houses = reader.query("SELECT houses FROM address ORDER BY id LIMIT 1") { it.bytes(0) }.single()
        // The first street in the order of the names is "Bahnhofstrasse", its first house number 10.
        assertArrayEquals(byteArrayOf(2, '1'.code.toByte(), '0'.code.toByte()), houses?.copyOf(3))
        assertNull(reader.query("SELECT NULL") { it.bytes(0) }.single())
    }

    @Test
    fun theGridOfABoxIsReadWithARecursiveStatement() {
        // Every statement shape the reader uses must run on Android's SQLite: the rows of cells of a box.
        val places =
            reader.query(
                "WITH RECURSIVE band(y) AS (SELECT ? UNION ALL SELECT y + 1 FROM band WHERE y < ?) " +
                    "SELECT COALESCE(SUM(c.places), 0), COUNT(*) FROM band CROSS JOIN cell c " +
                    "ON c.id BETWEEN band.y * 65536 + ? AND band.y * 65536 + ?",
                listOf(13_690L, 13_710L, 18_790L, 18_810L),
            ) { it.long(0) to it.long(1) }
        assertEquals(listOf(25L to 11L), places)
    }

    @Test
    fun readingChangesNoByteOfTheFile() {
        reader.query("SELECT COUNT(*) FROM place") { it.long(0) }
        reader.close()
        assertEquals(before, sha256(file))
        assertEquals("no journal and no other file beside it", listOf("seldwyla.search.db"), dir.list()?.toList())
    }

    @Test
    fun aFileThatIsNoDatabaseIsRefusedAndLeftWhereItIs() {
        val damaged = File(dir, "damaged.search.db").apply { writeBytes(ByteArray(8192) { 7 }) }
        // Android's own handler deletes a database it finds damaged; a region's file is the downloads' to replace.
        assertThrows(Exception::class.java) {
            val opened = AndroidSqliteReader(damaged.toOkioPath())
            try {
                opened.query("SELECT COUNT(*) FROM place") { it.long(0) }
            } finally {
                opened.close()
            }
        }
        assertTrue("the damaged file was deleted", damaged.exists())
        assertEquals(8192L, damaged.length())
    }
}
