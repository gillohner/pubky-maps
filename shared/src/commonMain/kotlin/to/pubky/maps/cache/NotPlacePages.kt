package to.pubky.maps.cache

import app.cash.sqldelight.db.SqlDriver
import to.pubky.maps.cache.db.CacheDatabase

/**
 * The web pages Pinakes answered are no place, with when (epoch ms), kept on the phone so a bookmark,
 * tag or collection item on one stays hidden after the app restarts
 * ([to.pubky.maps.account.PinakesWebPagePlaces]). Calls block on disk: call them off the main thread.
 */
interface NotPlacePages {
    /** By page, when it was answered no place; the answers older than [since] are deleted first. */
    fun read(since: Long): Map<String, Long>

    /**
     * Keeps, by page, when [notPlaces] were answered no place and forgets the answers for [places]
     * (their card is a place now), all in one write.
     */
    fun write(
        notPlaces: Map<String, Long>,
        places: Set<String>,
    )

    /** Forgets every answer. */
    fun clear()
}

/**
 * [NotPlacePages] in the account cache's database: the pages name what the user bookmarked, tagged
 * or collected, so [SqlAccountCache] deletes them with the account's other data.
 */
class SqlNotPlacePages(
    driver: SqlDriver,
) : NotPlacePages {
    private val queries = CacheDatabase(driver).cacheQueries

    override fun read(since: Long): Map<String, Long> =
        queries.transactionWithResult {
            queries.deleteNotPlacePagesBefore(since)
            queries.notPlacePages().executeAsList().associate { it.uri to it.answered_at }
        }

    override fun write(
        notPlaces: Map<String, Long>,
        places: Set<String>,
    ) {
        // One transaction: each write of its own waits for the disk (about 4 ms each on a desktop disk).
        queries.transaction {
            notPlaces.forEach { (uri, answeredAt) -> queries.putNotPlacePage(uri, answeredAt) }
            places.forEach { queries.deleteNotPlacePage(it) }
        }
    }

    override fun clear() {
        queries.deleteNotPlacePages()
    }
}
