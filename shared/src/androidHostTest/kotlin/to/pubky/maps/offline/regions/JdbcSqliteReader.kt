package to.pubky.maps.offline.regions

import okio.Path
import okio.Path.Companion.toPath
import java.io.File
import java.sql.Connection
import java.sql.DriverManager

/** The made-up region of the pipeline's tests, built by its tool (see the fixture folder's README). */
internal val SELDWYLA: Path = "src/commonTest/fixtures/regions-search/seldwyla.search.db".toPath()

/**
 * A [SqliteReader] on this machine's SQLite, opened read-only as the app opens a region's search
 * file on a phone (there with Android's SQLite, [AndroidSqliteReader]).
 */
internal class JdbcSqliteReader(
    path: Path,
) : SqliteReader {
    private val connection: Connection = DriverManager.getConnection("jdbc:sqlite:file:${File(path.toString()).absolutePath}?mode=ro")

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
