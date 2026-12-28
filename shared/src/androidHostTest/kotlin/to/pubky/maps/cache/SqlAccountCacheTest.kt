package to.pubky.maps.cache

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import to.pubky.maps.cache.db.CacheDatabase
import to.pubky.maps.write.SqlWriteStore
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertNull

/** The SQLite cache on this machine's SQLite (the app uses Android's). */
class SqlAccountCacheTest {
    private val dir: File = Files.createTempDirectory("cache").toFile()
    private val file = File(dir, "account-cache.db")

    private fun open(): Pair<JdbcSqliteDriver, SqlAccountCache> {
        val created = file.exists()
        val driver = JdbcSqliteDriver("jdbc:sqlite:${file.path}", Properties())
        if (!created) CacheDatabase.Schema.create(driver)
        return driver to SqlAccountCache(driver)
    }

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private val account =
        CachedAccount(
            publicKey = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo",
            name = "Ada",
            refreshedAt = 1_000,
            tags =
                listOf(
                    CachedTag("/pub/social/v1/tags/a.json", "geo:47.1,8.5", "bench", 10),
                    CachedTag("/pub/social/v1/tags/b.json", "https://www.openstreetmap.org/node/1", "coffee", 30),
                ),
            bookmarks = listOf(CachedBookmark("/priv/social/v1/bookmarks/x.json", "geo:1,2", savedAt = 1_500L)),
            otherTags =
                mapOf(
                    "/pub/social/v1/tags/c.json" to "pubky://8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo/pub/pubky.app/posts/1",
                    "/pub/social/v1/tags/d.json" to
                        "pubky://8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo/pub/pubky.app/profile.json",
                ),
            postTags =
                listOf(
                    CachedTag(
                        "/pub/social/v1/tags/p1.json",
                        "pubky://8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo/pub/maps/v1/posts/0034GTJ9NFM00",
                        "still-there",
                        40,
                    ),
                ),
        )

    @Test
    fun whatWasStoredIsReadAfterTheAppRestartsNewestTagFirst() {
        val (driver, cache) = open()
        cache.replace(account)
        driver.close()

        val (again, reopened) = open()
        val read = reopened.read()!!
        again.close()

        assertEquals(account.copy(tags = account.tags.reversed()), read)
    }

    @Test
    fun anotherAccountStartsEmptyAndTheSameOneKeepsItsData() {
        val (driver, cache) = open()
        cache.replace(account)

        cache.begin(account.publicKey)
        assertEquals(2, cache.read()!!.tags.size)

        cache.begin("o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo")
        assertEquals(
            CachedAccount("o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo", null, null, emptyList(), emptyList()),
            cache.read(),
        )
        // The switch deleted the rows: the new account's own are written even when they are the same.
        cache.replace(account.copy(publicKey = "o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo"))
        assertEquals(account.otherTags, cache.read()!!.otherTags)
        driver.close()
    }

    @Test
    fun clearDeletesEverything() {
        val (driver, cache) = open()
        cache.replace(account)

        cache.clear()

        assertNull(cache.read())
        cache.begin(account.publicKey)
        assertEquals(emptyMap(), cache.read()!!.otherTags, "the other tag files are deleted with the account")
        driver.close()
    }

    @Test
    fun clearDeletesTheWebPagesAnsweredNoPlace() {
        val (driver, cache) = open()
        val pages = SqlNotPlacePages(driver)
        cache.replace(account)
        pages.write(mapOf("https://news.example.org/a-story" to 5), emptySet())

        cache.clear()

        assertEquals(emptyMap(), pages.read(since = 0), "they name what the user bookmarked")
        driver.close()
    }

    @Test
    fun theWebPagesAnsweredNoPlaceAreReadAfterTheAppRestarts() {
        val (driver, _) = open()
        val pages = SqlNotPlacePages(driver)
        pages.write(
            mapOf(
                "https://news.example.org/a-story" to 5,
                "https://news.example.org/old" to 1,
                "https://news.example.org/now-a-place" to 5,
            ),
            emptySet(),
        )
        pages.write(
            mapOf("https://news.example.org/a-story" to 7),
            setOf("https://news.example.org/now-a-place", "https://news.example.org/never"),
        )
        driver.close()

        val (again, _) = open()
        val reopened = SqlNotPlacePages(again)
        assertEquals(mapOf("https://news.example.org/a-story" to 7L), reopened.read(since = 2), "newest answer; older than since left out")
        assertEquals(mapOf("https://news.example.org/a-story" to 7L), reopened.read(since = 0), "the old one was deleted")
        again.close()
    }

    @Test
    fun theWebPagesAnsweredNoPlaceAreWrittenAllOrNone() {
        val (driver, _) = open()
        val pages = SqlNotPlacePages(driver)
        // A disk that fails on the second page, as a full one.
        driver.execute(
            null,
            "CREATE TRIGGER full BEFORE INSERT ON not_place_page WHEN NEW.uri LIKE '%/2' BEGIN SELECT RAISE(ABORT, 'disk full'); END",
            0,
        )

        assertFails { pages.write(mapOf("https://news.example.org/1" to 5, "https://news.example.org/2" to 5), emptySet()) }

        assertEquals(emptyMap(), pages.read(since = 0), "one transaction")
        driver.close()
    }

    @Test
    fun aWriteThatKeepsTheOtherTagsDoesNotWriteThemAgain() {
        val (driver, cache) = open()
        cache.replace(account)
        // Rows the cache did not write: a replace that writes the other tags drops them.
        driver.execute(null, "INSERT INTO other_tag VALUES ('/pub/social/v1/tags/e.json', 'x')", 0)

        cache.replace(account.copy(tags = account.tags.take(1)))
        assertEquals(3, cache.read()!!.otherTags.size, "a tag write keeps the rows")
        assertEquals(1, cache.read()!!.tags.size)

        cache.replace(account.copy(otherTags = account.otherTags.filterKeys { it.endsWith("c.json") }))
        assertEquals(setOf("/pub/social/v1/tags/c.json"), cache.read()!!.otherTags.keys, "a refresh's new ones replace them")
        driver.close()
    }

    @Test
    fun aVersionFourCacheKeepsItsTagsAndGainsOtherTagFiles() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v4.db").path}", Properties())
        // The schema before the other tag files were kept: every table but other_tag, not_place_page and nameless_place.
        CacheDatabase.Schema.create(driver)
        driver.execute(null, "DROP TABLE bookmark", 0)
        driver.execute(null, "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)", 0)
        driver.execute(null, "DROP TABLE other_tag", 0)
        driver.execute(null, "DROP TABLE not_place_page", 0)
        driver.execute(null, "DROP TABLE nameless_place", 0)
        driver.execute(null, "DROP TABLE own_post", 0)
        driver.execute(null, "DROP TABLE own_rating", 0)
        driver.execute(null, "DROP TABLE pending_cover_delete", 0)
        driver.execute(null, "DROP TABLE post_tag", 0)
        driver.execute(null, "DROP TABLE account_flag", 0)
        driver.execute(null, "INSERT INTO account VALUES ('${account.publicKey}', 'Ada', 7)", 0)
        driver.execute(null, "INSERT INTO tag VALUES ('/pub/social/v1/tags/a.json', 'geo:47.1,8.5', 'bench', 10)", 0)
        assertEquals(14L, CacheDatabase.Schema.version)

        CacheDatabase.Schema.migrate(driver, 4, CacheDatabase.Schema.version)

        val cache = SqlAccountCache(driver)
        assertEquals(listOf("bench"), cache.read()!!.tags.map { it.label })
        assertEquals(emptyMap(), cache.read()!!.otherTags)
        cache.replace(account)
        assertEquals(account.otherTags, cache.read()!!.otherTags)
        driver.close()
    }

    @Test
    fun aVersionFiveCacheKeepsItsDataAndGainsTheWebPagesAnsweredNoPlace() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v5.db").path}", Properties())
        // The schema before the not-a-place answers were kept: every table but not_place_page, nameless_place, own_rating and pending_cover_delete.
        CacheDatabase.Schema.create(driver)
        driver.execute(null, "DROP TABLE bookmark", 0)
        driver.execute(null, "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)", 0)
        driver.execute(null, "DROP TABLE not_place_page", 0)
        driver.execute(null, "DROP TABLE nameless_place", 0)
        driver.execute(null, "DROP TABLE own_post", 0)
        driver.execute(null, "DROP TABLE own_rating", 0)
        driver.execute(null, "DROP TABLE pending_cover_delete", 0)
        driver.execute(null, "DROP TABLE post_tag", 0)
        driver.execute(null, "DROP TABLE account_flag", 0)
        driver.execute(null, "INSERT INTO account VALUES ('${account.publicKey}', 'Ada', 7)", 0)
        driver.execute(null, "INSERT INTO bookmark(path, place) VALUES ('/priv/social/v1/bookmarks/x.json', 'geo:1,2')", 0)

        CacheDatabase.Schema.migrate(driver, 5, CacheDatabase.Schema.version)

        assertEquals(listOf("geo:1,2"), SqlAccountCache(driver).read()!!.bookmarks.map { it.place })
        val pages = SqlNotPlacePages(driver)
        pages.write(mapOf("https://news.example.org/a-story" to 5), emptySet())
        assertEquals(mapOf("https://news.example.org/a-story" to 5L), pages.read(since = 0))
        driver.close()
    }

    @Test
    fun aVersionSixCacheKeepsItsDataAndGainsThePlacesAnsweredWithNoName() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v6.db").path}", Properties())
        // The schema before the places answered with no name were kept: every table but nameless_place, own_rating and pending_cover_delete.
        CacheDatabase.Schema.create(driver)
        driver.execute(null, "DROP TABLE bookmark", 0)
        driver.execute(null, "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)", 0)
        driver.execute(null, "DROP TABLE nameless_place", 0)
        driver.execute(null, "DROP TABLE own_post", 0)
        driver.execute(null, "DROP TABLE own_rating", 0)
        driver.execute(null, "DROP TABLE pending_cover_delete", 0)
        driver.execute(null, "DROP TABLE post_tag", 0)
        driver.execute(null, "DROP TABLE account_flag", 0)
        driver.execute(null, "INSERT INTO account VALUES ('${account.publicKey}', 'Ada', 7)", 0)
        driver.execute(null, "INSERT INTO not_place_page VALUES ('https://news.example.org/a-story', 5)", 0)

        CacheDatabase.Schema.migrate(driver, 6, CacheDatabase.Schema.version)

        assertEquals("Ada", SqlAccountCache(driver).read()?.name)
        assertEquals(mapOf("https://news.example.org/a-story" to 5L), SqlNotPlacePages(driver).read(since = 0))
        val store = SqlWriteStore(driver)
        store.putNamelessPlaces(setOf("https://osm.org/node/1"), answeredAt = 5)
        assertEquals(setOf("https://osm.org/node/1"), store.namelessPlaces(since = 0, until = 10))
        driver.close()
    }

    @Test
    fun aVersionSevenCacheKeepsItsBookmarksAndGainsSavedAt() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v7.db").path}", Properties())
        CacheDatabase.Schema.create(driver)
        driver.execute(null, "DROP TABLE bookmark", 0)
        driver.execute(null, "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)", 0)
        driver.execute(null, "DROP TABLE own_post", 0)
        driver.execute(null, "DROP TABLE own_rating", 0)
        driver.execute(null, "DROP TABLE pending_cover_delete", 0)
        driver.execute(null, "DROP TABLE post_tag", 0)
        driver.execute(null, "DROP TABLE account_flag", 0)
        driver.execute(null, "INSERT INTO account VALUES ('${account.publicKey}', 'Ada', 7)", 0)
        driver.execute(null, "INSERT INTO bookmark VALUES ('/priv/social/v1/bookmarks/x.json', 'geo:1,2')", 0)

        CacheDatabase.Schema.migrate(driver, 7, CacheDatabase.Schema.version)

        val cache = SqlAccountCache(driver)
        assertEquals(listOf(CachedBookmark("/priv/social/v1/bookmarks/x.json", "geo:1,2", 0L)), cache.read()!!.bookmarks)
        cache.replace(account)
        assertEquals(listOf(CachedBookmark("/priv/social/v1/bookmarks/x.json", "geo:1,2", 1_500L)), cache.read()!!.bookmarks)
        driver.close()
    }
}
