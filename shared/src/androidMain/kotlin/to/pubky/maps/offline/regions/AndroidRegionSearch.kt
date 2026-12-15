package to.pubky.maps.offline.regions

import android.database.DatabaseErrorHandler
import android.database.sqlite.SQLiteCursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteDatabaseCorruptException
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch
import okio.Path

private const val TAG = "PubkyMapsRegionSearch"

/**
 * The search files of the regions on the phone ([downloads]), read with Android's SQLite. The file
 * of a region that is deleted or updated is closed as that happens ([scope] follows the regions).
 * [log] (debug builds) writes how long each search of the regions took and how many places it
 * found, never its text: the emulator test reads the times.
 */
fun androidRegionSearch(
    downloads: RegionDownloads,
    scope: CoroutineScope,
    log: Boolean,
): RegionSearch {
    val search =
        RegionSearch(
            phone = downloads.state,
            pathOf = downloads::pathOf,
            open = ::AndroidSqliteReader,
            lock =
                object : Lock {
                    override fun <T> withLock(block: () -> T): T = synchronized(this, block)
                },
            searched = if (log) ({ millis, places -> Log.d(TAG, "searched the regions in $millis ms: $places places") }) else null,
        )
    scope.launch { downloads.state.collect { search.closeGone() } }
    return search
}

/**
 * An SQLite file opened read-only: Android then neither changes its journal mode nor writes its
 * locale table into it, so a downloaded file keeps the bytes its SHA-256 was checked for. A file
 * SQLite finds damaged is left where it is: Android's own handler would delete it, and a region's
 * file is the downloads' to replace. Android's database object lets any thread ask.
 */
class AndroidSqliteReader(
    path: Path,
) : SqliteReader {
    private val db: SQLiteDatabase =
        damagedAsSuch {
            SQLiteDatabase.openDatabase(
                path.toString(),
                null,
                SQLiteDatabase.OPEN_READONLY or SQLiteDatabase.NO_LOCALIZED_COLLATORS,
                // Android's default deletes a database it finds damaged.
                DatabaseErrorHandler { },
            )
        }

    /** What SQLite calls no database or a damaged one is told apart from a disk that does not answer. */
    private inline fun <T> damagedAsSuch(ask: () -> T): T =
        try {
            ask()
        } catch (e: SQLiteDatabaseCorruptException) {
            throw SqliteDamagedException(e.message ?: "SQLite finds the file damaged")
        }

    override fun <T> query(
        sql: String,
        args: List<Any?>,
        read: (SqliteRow) -> T,
    ): List<T> =
        damagedAsSuch {
            // The arguments are bound with their types: Android's plain query takes texts only, and a
            // number compared as a text is not the number.
            val cursor =
                db.rawQueryWithFactory(
                    { _, driver, editTable, query ->
                        args.forEachIndexed { index, arg ->
                            when (arg) {
                                null -> query.bindNull(index + 1)
                                is Long -> query.bindLong(index + 1, arg)
                                is Int -> query.bindLong(index + 1, arg.toLong())
                                is String -> query.bindString(index + 1, arg)
                                else -> throw IllegalArgumentException("An argument must be a whole number, a text or null")
                            }
                        }
                        SQLiteCursor(driver, editTable, query)
                    },
                    sql,
                    null,
                    // No table is edited through this cursor.
                    "",
                )
            cursor.use {
                val row =
                    object : SqliteRow {
                        override fun long(column: Int): Long? = if (cursor.isNull(column)) null else cursor.getLong(column)

                        override fun text(column: Int): String? = if (cursor.isNull(column)) null else cursor.getString(column)

                        override fun bytes(column: Int): ByteArray? = if (cursor.isNull(column)) null else cursor.getBlob(column)
                    }
                val rows = ArrayList<T>()
                while (cursor.moveToNext()) rows += read(row)
                rows
            }
        }

    override fun close() = db.close()
}
