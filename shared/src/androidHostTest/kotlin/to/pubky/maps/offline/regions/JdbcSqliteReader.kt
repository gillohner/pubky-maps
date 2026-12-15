package to.pubky.maps.offline.regions

import okio.Path
import okio.Path.Companion.toPath
import java.io.ByteArrayOutputStream
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** The made-up region of the pipeline's tests, built by its tool (see the fixture folder's README). */
internal val SELDWYLA: Path = "src/commonTest/fixtures/regions-search/seldwyla.search.db".toPath()

/**
 * The made-up region with a street among thousands, written to [copy] as the pipeline would write
 * it: 150 more address streets with the word "kirchgasse", [hinterwil] with the word "hinterwil"
 * (2,100 are more than a search looks up for one word), and after them all "Kirchgasse Hinterwil", whose houses are
 * 41 (node 500), 4.1 (node 501), 1.1 (node 502), 1 (node 503), 12bis (node 504) and four houses 9
 * that are no elements of their own: the first, one 70 m north of it, one 320 m north of it and
 * one 2 km east.
 */
internal fun crowdedSeldwyla(
    copy: File,
    hinterwil: Int = 2_100,
): File {
    File(SELDWYLA.toString()).copyTo(copy, overwrite = true)
    // A row of the address table: for each house its number, its distance from the cell's corner
    // (47 N, 8 E), its element (id times 4, plus the type) and its postcode and town, as varints.
    val houses = ByteArrayOutputStream()

    fun varint(value: Long) {
        var rest = value
        while (rest >= 0x80) {
            houses.write((rest and 0x7f).toInt() or 0x80)
            rest = rest shr 7
        }
        houses.write(rest.toInt())
    }

    fun house(
        number: String,
        lat: Long,
        lon: Long,
        node: Long?,
    ) {
        val text = number.encodeToByteArray()
        varint(text.size.toLong())
        houses.write(text)
        varint(lat)
        varint(lon)
        varint(node?.let { it * 4 } ?: 0)
        varint(0)
    }
    house("41", 30_000, 30_000, 500)
    house("4.1", 31_000, 30_000, 501)
    house("1.1", 32_000, 30_000, 502)
    house("1", 33_000, 30_000, 503)
    house("9", 34_000, 30_000, null)
    house("9", 34_000, 300_000, null)
    // A unit is 1e-7 degrees, 11 mm to the north: 6,300 units are 70 m, 28,800 units 320 m.
    house("9", 40_300, 30_000, null)
    house("9", 62_800, 30_000, null)
    house("12bis", 36_000, 30_000, 504)
    DriverManager.getConnection("jdbc:sqlite:${copy.absolutePath}").use { db ->
        db.autoCommit = false
        val kirchgasse = 12L
        val hinterwilTerm = 9L
        val street = db.prepareStatement("INSERT INTO street (id, name) VALUES (?, ?)")
        val word = db.prepareStatement("INSERT INTO street_word (term, street) VALUES (?, ?)")

        fun add(
            id: Long,
            name: String,
            vararg terms: Long,
        ) {
            street.setLong(1, id)
            street.setString(2, name)
            street.executeUpdate()
            for (term in terms) {
                word.setLong(1, term)
                word.setLong(2, id)
                word.executeUpdate()
            }
        }
        for (id in 4L..153L) add(id, "Kirchgasse Ost $id", kirchgasse)
        for (id in 1_000L until 1_000L + hinterwil) add(id, "Hinterwil $id", hinterwilTerm)
        add(5_000, "Kirchgasse Hinterwil", kirchgasse, hinterwilTerm)
        db.createStatement().use { statement ->
            statement.executeUpdate("UPDATE term SET streets = streets + 151 WHERE id = $kirchgasse")
            statement.executeUpdate("UPDATE term SET streets = streets + ${hinterwil + 1} WHERE id = $hinterwilTerm")
        }
        db.prepareStatement("INSERT INTO address (id, houses) VALUES (?, ?)").use { address ->
            // The street's row in the address cell of the old town: row 1370 and column 1880 of the address grid.
            address.setLong(1, 5_000L * 8_388_608 + 1_370 * 4_096 + 1_880)
            address.setBytes(2, houses.toByteArray())
            address.executeUpdate()
        }
        street.close()
        word.close()
        db.commit()
    }
    return copy
}

/**
 * A [SqliteReader] on this machine's SQLite, opened read-only as the app opens a region's search
 * file on a phone (there with Android's SQLite, [AndroidSqliteReader]).
 */
internal class JdbcSqliteReader(
    path: Path,
) : SqliteReader {
    private val connection: Connection = DriverManager.getConnection("jdbc:sqlite:file:${File(path.toString()).absolutePath}?mode=ro")

    /** Statements that fail as a disk that does not answer fails: counted down, for tests. */
    var failing = 0

    /** How many statements were run. */
    var queries = 0
        private set

    var closed = false
        private set

    @Synchronized
    override fun <T> query(
        sql: String,
        args: List<Any?>,
        read: (SqliteRow) -> T,
    ): List<T> {
        check(!closed) { "The file is closed" }
        queries++
        if (failing > 0) {
            failing--
            throw java.io.IOException("disk I/O error")
        }
        try {
            return ask(sql, args, read)
        } catch (e: java.sql.SQLException) {
            // As Android's SQLite tells them apart: no database, or a damaged one.
            if (e.message.orEmpty().let { "SQLITE_NOTADB" in it || "SQLITE_CORRUPT" in it }) {
                throw SqliteDamagedException(
                    e.message.orEmpty(),
                )
            }
            throw e
        }
    }

    private fun <T> ask(
        sql: String,
        args: List<Any?>,
        read: (SqliteRow) -> T,
    ): List<T> {
        connection.prepareStatement(sql).use { statement ->
            args.forEachIndexed { index, arg ->
                when (arg) {
                    null -> statement.setNull(index + 1, java.sql.Types.NULL)
                    is Long -> statement.setLong(index + 1, arg)
                    is Int -> statement.setLong(index + 1, arg.toLong())
                    is String -> statement.setString(index + 1, arg)
                    else -> throw IllegalArgumentException("An argument must be a whole number, a text or null")
                }
            }
            statement.executeQuery().use { results ->
                val row =
                    object : SqliteRow {
                        override fun long(column: Int): Long? = results.getLong(column + 1).takeUnless { results.wasNull() }

                        override fun text(column: Int): String? = results.getString(column + 1)

                        override fun bytes(column: Int): ByteArray? = results.getBytes(column + 1)
                    }
                val rows = ArrayList<T>()
                while (results.next()) rows += read(row)
                return rows
            }
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        connection.close()
    }
}
