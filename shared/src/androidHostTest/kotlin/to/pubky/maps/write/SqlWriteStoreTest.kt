package to.pubky.maps.write

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.SqlAccountCache
import to.pubky.maps.cache.db.CacheDatabase
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.write.db.PhoneDataDatabase
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

private const val USER = "8pinxxgqs41n4aididenw5apqp1urfmzdztr8jt4abrkdn435ewo"

/** The outbox, lists and phone-only data on this machine's SQLite (the app uses Android's). */
class SqlWriteStoreTest {
    private val dir: File = Files.createTempDirectory("writes").toFile()

    @AfterTest
    fun cleanUp() {
        dir.deleteRecursively()
    }

    private fun accountDb(): JdbcSqliteDriver {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "account-cache.db").path}", Properties())
        CacheDatabase.Schema.create(driver)
        return driver
    }

    private val tag = WriteOp.Tag("https://www.openstreetmap.org/node/1", "coffee")
    private val photo =
        WriteOp.Photo(
            "geo:47.1,8.5",
            "/data/x.photo",
            "A bench",
            5,
            "/pub/social/v1/files/F.jpg",
            "/pub/social/v1/posts/I/I.json",
            "pubky://x",
            "{}",
        )
    private val list = OwnList("pubky://$USER/pub/social/v1/posts/0034A0000000", Kept.Public, "Coffee", listOf("geo:1,2"))
    private val privateList = OwnList("pubky://$USER/priv/social/v1/posts/0034A0000001", Kept.Private, "Secret", emptyList())

    @Test
    fun theOutboxKeepsWritesInOrderAndForgetsSentOnes() {
        val store = SqlWriteStore(accountDb())
        val first = store.enqueue(tag)
        val second = store.enqueue(photo)
        assertTrue(second.seq > first.seq)
        assertEquals(listOf(first, second), store.queue())

        store.remove(first.seq)

        assertEquals(listOf(second), store.queue())
    }

    @Test
    fun theOutboxDecodesLegacySinglePhotoAndStoresMultiPhoto() {
        val db = accountDb()
        CacheDatabase(db).cacheQueries.putOutbox(
            """{"type":"photo","place":"geo:47.1,8.5","file":"/data/old.photo","caption":"Legacy","at":5,"filePath":"/pub/social/v1/files/OLD.jpg","path":"/pub/social/v1/posts/OLD/OLD.json","uri":"pubky://x","json":"{}"}""",
        )
        val multi =
            WriteOp.Photo(
                place = "geo:47.1,8.5",
                caption = "Multi",
                at = 10,
                path = "/pub/social/v1/posts/M/M.json",
                uri = "pubky://x/m",
                json = "{}",
                files =
                    listOf(
                        WriteOp.PhotoUpload("/data/1.photo", "/pub/social/v1/files/F1.jpg"),
                        WriteOp.PhotoUpload("/data/2.photo", "/pub/social/v1/files/F2.jpg"),
                    ),
            )
        val store = SqlWriteStore(db)
        store.enqueue(multi)

        val queued = store.queue()
        assertEquals(2, queued.size)
        val legacy = queued[0].op as WriteOp.Photo
        assertEquals(listOf(WriteOp.PhotoUpload("/data/old.photo", "/pub/social/v1/files/OLD.jpg")), legacy.uploads)
        val decodedMulti = queued[1].op as WriteOp.Photo
        assertEquals(2, decodedMulti.uploads.size)
        assertEquals("/data/2.photo", decodedMulti.uploads[1].file)
    }

    @Test
    fun theOutboxDecodesLegacySaveAndCreateListWithoutNewFields() {
        val db = accountDb()
        val queries = CacheDatabase(db).cacheQueries
        queries.putOutbox("""{"type":"save","place":"geo:47.1,8.5"}""")
        queries.putOutbox(
            """{"type":"list_create","place":"geo:47.1,8.5","name":"Walks","private":true,"path":"/priv/social/v1/posts/1/1.json","uri":"pubky://x/1","json":"{}"}""",
        )
        val store = SqlWriteStore(db)
        val queued = store.queue()
        assertEquals(2, queued.size)
        val save = queued[0].op as WriteOp.Save
        assertEquals("geo:47.1,8.5", save.place)
        assertEquals(0L, save.savedAt)
        val create = queued[1].op as WriteOp.CreateList
        assertEquals(listOf("geo:47.1,8.5"), create.items)
        assertEquals(emptyList(), create.places)
    }

    @Test
    fun listsAreReplacedPerRoot() {
        val store = SqlWriteStore(accountDb())
        store.replaceLists(private = false, listOf(list))
        store.replaceLists(private = true, listOf(privateList))
        store.replaceLists(private = false, emptyList())

        assertEquals(listOf(privateList), store.lists())

        store.putList(privateList.copy(items = listOf("geo:3,4")))
        assertEquals(listOf("geo:3,4"), store.lists().single().items)
    }

    @Test
    fun aListKeepsItsCountOfOtherAppsLinks() {
        val db = accountDb()
        val store = SqlWriteStore(db)
        val mixed = list.copy(otherItems = 3)
        store.replaceLists(private = false, listOf(mixed))

        assertEquals(listOf(mixed), store.lists())

        // A list kept before the count existed reads with no other links counted, as it was kept, until the next scan.
        CacheDatabase(db).cacheQueries.putOwnList(
            "pubky://$USER/pub/social/v1/posts/0034A0000009",
            0L,
            """{"uri":"pubky://$USER/pub/social/v1/posts/0034A0000009","kept":"Public","name":"Old","items":["geo:1,2"]}""",
        )
        assertEquals(0, store.lists().single { it.name == "Old" }.otherItems)
    }

    @Test
    fun knownNonListsAndNamesAreKept() {
        val store = SqlWriteStore(accountDb())
        store.addOtherPosts(private = false, listOf("A", "B"))
        store.addOtherPosts(private = true, listOf("C"))
        store.putLabel("geo:1,2", "Bench")
        store.putPoint("https://osm.org/node/1", GeoPoint(47.37, 8.54))
        store.putPoint("https://osm.org/node/1", GeoPoint(47.38, 8.55))
        store.putSummary("https://osm.org/node/1", KeptSummary("Café · Hottingen, Zürich", partial = true))
        store.putSummary("https://osm.org/node/1", KeptSummary("Café · Napfgasse 4, 8001 Zürich"))
        store.putSummary("geo:1,2", KeptSummary("Bench · Lindenhof, Zürich", partial = true))

        assertEquals(setOf("A", "B"), store.otherPosts(false).toSet())
        assertEquals(listOf("C"), store.otherPosts(true))
        assertEquals(mapOf("geo:1,2" to "Bench"), store.labels())
        assertEquals(mapOf("https://osm.org/node/1" to GeoPoint(47.38, 8.55)), store.points())
        assertEquals(
            mapOf(
                "https://osm.org/node/1" to KeptSummary("Café · Napfgasse 4, 8001 Zürich"),
                "geo:1,2" to KeptSummary("Bench · Lindenhof, Zürich", partial = true),
            ),
            store.summaries(),
        )
    }

    @Test
    fun thePlacesAnsweredWithNoNameAreKeptForTheirTime() {
        val store = SqlWriteStore(accountDb())
        store.putNamelessPlaces(setOf("https://osm.org/node/1", "https://osm.org/node/2"), answeredAt = 100)
        store.putNamelessPlaces(setOf("https://osm.org/node/2", "https://news.example.org/a-story"), answeredAt = 200)
        store.putNamelessPlaces(setOf("https://osm.org/node/3"), answeredAt = 300)

        assertEquals(
            setOf("https://osm.org/node/1", "https://osm.org/node/2", "https://news.example.org/a-story", "https://osm.org/node/3"),
            store.namelessPlaces(since = 100, until = 300),
        )
        assertEquals(
            setOf("https://osm.org/node/2", "https://news.example.org/a-story"),
            store.namelessPlaces(since = 150, until = 250),
            "older ones and ones timed after now (a clock set back) go; a place answered again counts from then",
        )
        assertEquals(
            setOf("https://osm.org/node/2", "https://news.example.org/a-story"),
            store.namelessPlaces(since = 0, until = 1_000),
            "deleted, not only skipped",
        )
    }

    @Test
    fun aRefreshKeepsTheOutboxAndSignOutDeletesIt() {
        val driver = accountDb()
        val store = SqlWriteStore(driver)
        val cache = SqlAccountCache(driver)
        cache.begin(USER)
        store.enqueue(tag)
        store.putList(list)
        store.putLabel("geo:1,2", "Bench")
        store.putPoint("geo:1,2", GeoPoint(1.0, 2.0))
        store.putSummary("geo:1,2", KeptSummary("Bench · Lindenhof, Zürich"))
        store.putNamelessPlaces(setOf("https://osm.org/node/1"), answeredAt = 5)

        cache.replace(CachedAccount(USER, "Ada", 1, emptyList(), emptyList()))
        assertEquals(setOf("https://osm.org/node/1"), store.namelessPlaces(since = 0, until = 10))
        assertEquals(1, store.queue().size, "a refresh of the cache keeps what waits to be sent")
        assertEquals(1, store.lists().size)

        cache.clear()
        assertEquals(emptyList(), store.queue())
        assertEquals(emptyList(), store.lists())
        assertEquals(emptyMap(), store.labels())
        assertEquals(emptyMap(), store.points(), "where the user's saved places are goes with the account")
        assertEquals(emptyMap(), store.summaries())
        assertEquals(emptySet(), store.namelessPlaces(since = 0, until = 10), "which of the user's places Pinakes knows goes too")
    }

    @Test
    fun theNoNameAnswersAreForgottenTogetherAndTheOtherDataStays() {
        val driver = accountDb()
        val store = SqlWriteStore(driver)
        SqlAccountCache(driver).begin(USER)
        store.putLabel("geo:1,2", "Bench")
        store.putNamelessPlaces(setOf("https://osm.org/node/1", "https://osm.org/node/2"), answeredAt = 5)

        store.forgetNamelessPlaces()

        assertEquals(emptySet(), store.namelessPlaces(since = 0, until = 10))
        assertEquals(mapOf("geo:1,2" to "Bench"), store.labels(), "the names found stay")
        store.putNamelessPlaces(setOf("https://osm.org/node/3"), answeredAt = 6)
        assertEquals(setOf("https://osm.org/node/3"), store.namelessPlaces(since = 0, until = 10))
    }

    @Test
    fun anotherAccountStartsWithAnEmptyOutbox() {
        val driver = accountDb()
        val store = SqlWriteStore(driver)
        val cache = SqlAccountCache(driver)
        cache.begin(USER)
        store.enqueue(tag)
        store.putNamelessPlaces(setOf("https://osm.org/node/1"), answeredAt = 5)

        cache.begin("o1gg96ewuojmopcjbz8895478wdtxtzzuxnfjjz8o8e77csa1ngo")

        assertEquals(emptyList(), store.queue())
        assertEquals(emptySet(), store.namelessPlaces(since = 0, until = 10), "the other account's places are not this one's")
    }

    @Test
    fun aVersionOneCacheIsMigrated() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "old.db").path}", Properties())
        // The schema the first released cache had.
        listOf(
            "CREATE TABLE account (public_key TEXT NOT NULL PRIMARY KEY, name TEXT, refreshed_at INTEGER)",
            "CREATE TABLE tag (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, label TEXT NOT NULL, created_at INTEGER NOT NULL)",
            "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)",
            "INSERT INTO account VALUES ('$USER', 'Ada', 7)",
        ).forEach { driver.execute(null, it, 0) }
        assertEquals(14L, CacheDatabase.Schema.version)

        CacheDatabase.Schema.migrate(driver, 1, CacheDatabase.Schema.version)

        assertEquals("Ada", SqlAccountCache(driver).read()?.name)
        val store = SqlWriteStore(driver)
        store.enqueue(tag)
        assertEquals(tag, store.queue().single().op)
        store.putPoint("geo:1,2", GeoPoint(1.0, 2.0))
        assertEquals(GeoPoint(1.0, 2.0), store.points()["geo:1,2"])
    }

    @Test
    fun aVersionTwoCacheKeepsItsOutboxAndNamesAndGainsPoints() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v2.db").path}", Properties())
        // The schema before saved places had points: version 1's tables plus 1.sqm.
        listOf(
            "CREATE TABLE account (public_key TEXT NOT NULL PRIMARY KEY, name TEXT, refreshed_at INTEGER)",
            "CREATE TABLE tag (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, label TEXT NOT NULL, created_at INTEGER NOT NULL)",
            "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)",
            "CREATE TABLE outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, op TEXT NOT NULL)",
            "CREATE TABLE own_list (uri TEXT NOT NULL PRIMARY KEY, private INTEGER NOT NULL, list TEXT NOT NULL)",
            "CREATE TABLE other_post (private INTEGER NOT NULL, id TEXT NOT NULL, PRIMARY KEY (private, id))",
            "CREATE TABLE place_label (place TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL)",
            "INSERT INTO place_label VALUES ('geo:1,2', 'Bench')",
        ).forEach { driver.execute(null, it, 0) }
        // The outbox is the same in both versions: a write waiting before the update.
        SqlWriteStore(driver).enqueue(tag)

        CacheDatabase.Schema.migrate(driver, 2, CacheDatabase.Schema.version)

        val store = SqlWriteStore(driver)
        assertEquals(tag, store.queue().single().op)
        assertEquals(mapOf("geo:1,2" to "Bench"), store.labels())
        assertEquals(emptyMap(), store.points())
        store.putPoint("geo:1,2", GeoPoint(1.0, 2.0))
        assertEquals(mapOf("geo:1,2" to GeoPoint(1.0, 2.0)), store.points())
    }

    @Test
    fun aVersionThreeCacheKeepsItsNamesAndPointsAndGainsSummaries() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v3.db").path}", Properties())
        // The schema before saved places had summaries: version 2's tables plus 2.sqm.
        listOf(
            "CREATE TABLE account (public_key TEXT NOT NULL PRIMARY KEY, name TEXT, refreshed_at INTEGER)",
            "CREATE TABLE tag (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, label TEXT NOT NULL, created_at INTEGER NOT NULL)",
            "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)",
            "CREATE TABLE outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, op TEXT NOT NULL)",
            "CREATE TABLE own_list (uri TEXT NOT NULL PRIMARY KEY, private INTEGER NOT NULL, list TEXT NOT NULL)",
            "CREATE TABLE other_post (private INTEGER NOT NULL, id TEXT NOT NULL, PRIMARY KEY (private, id))",
            "CREATE TABLE place_label (place TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL)",
            "CREATE TABLE place_point (place TEXT NOT NULL PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL)",
            "INSERT INTO place_label VALUES ('geo:1,2', 'Bench')",
            "INSERT INTO place_point VALUES ('geo:1,2', 1.0, 2.0)",
        ).forEach { driver.execute(null, it, 0) }

        CacheDatabase.Schema.migrate(driver, 3, CacheDatabase.Schema.version)

        val store = SqlWriteStore(driver)
        assertEquals(mapOf("geo:1,2" to "Bench"), store.labels())
        assertEquals(mapOf("geo:1,2" to GeoPoint(1.0, 2.0)), store.points())
        assertEquals(emptyMap(), store.summaries())
        store.putSummary("geo:1,2", KeptSummary("Bench · Lindenhof, Zürich"))
        assertEquals(mapOf("geo:1,2" to KeptSummary("Bench · Lindenhof, Zürich")), store.summaries())
        SqlAccountCache(driver).clear()
        assertEquals(emptyMap(), store.summaries(), "sign-out deletes them with the account")
    }

    @Test
    fun aVersionEightCacheGainsOwnRatingsAndSignOutClearsThem() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v8.db").path}", Properties())
        CacheDatabase.Schema.create(driver)
        driver.execute(null, "DROP TABLE own_post", 0)
        driver.execute(null, "DROP TABLE own_rating", 0)
        driver.execute(null, "DROP TABLE pending_cover_delete", 0)
        driver.execute(null, "DROP TABLE post_tag", 0)
        driver.execute(null, "DROP TABLE account_flag", 0)
        driver.execute(null, "INSERT INTO account VALUES ('$USER', 'Ada', 7)", 0)

        CacheDatabase.Schema.migrate(driver, 8, CacheDatabase.Schema.version)

        val store = SqlWriteStore(driver)
        assertEquals(emptyList(), store.ratings())
        val rating =
            OwnTypedPost(
                place = "https://www.openstreetmap.org/node/1",
                draft = TypedDraft.Rating(9, "Great"),
                at = 1234L,
                uri = "pubky://$USER/pub/social/v1/posts/r1",
            )
        store.putRating(rating)
        assertEquals(listOf(rating), store.ratings())
        store.deleteRating(rating.uri!!)
        assertEquals(emptyList(), store.ratings())

        store.replaceRatings(listOf(rating))
        assertEquals(listOf(rating), store.ratings())
        SqlAccountCache(driver).clear()
        assertEquals(emptyList(), store.ratings(), "sign-out clears own ratings")
        driver.close()
    }

    @Test
    fun aVersionNineCacheGainsOwnRatingsAndClearsPublicOtherPostsOnce() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v9-ratings.db").path}", Properties())
        CacheDatabase.Schema.create(driver)
        driver.execute(null, "DROP TABLE own_post", 0)
        driver.execute(
            null,
            """
            CREATE TABLE own_post (
                uri TEXT NOT NULL PRIMARY KEY,
                place TEXT NOT NULL,
                kind TEXT NOT NULL,
                text TEXT NOT NULL,
                at INTEGER NOT NULL,
                attachments TEXT NOT NULL
            )
            """.trimIndent(),
            0,
        )
        driver.execute(null, "DROP TABLE own_rating", 0)
        driver.execute(null, "DROP TABLE pending_cover_delete", 0)
        driver.execute(null, "DROP TABLE post_tag", 0)
        driver.execute(null, "DROP TABLE account_flag", 0)
        driver.execute(null, "INSERT INTO other_post VALUES (0, 'pub-old-rating')", 0)
        driver.execute(null, "INSERT INTO other_post VALUES (1, 'priv-old-other')", 0)

        CacheDatabase.Schema.migrate(driver, 9, CacheDatabase.Schema.version)

        val store = SqlWriteStore(driver)
        assertEquals(emptyList(), store.otherPosts(false), "public other_post rows clear once so earlier ratings are scanned")
        assertEquals(listOf("priv-old-other"), store.otherPosts(true))
        assertEquals(emptyList(), store.ratings())
        driver.close()
    }

    @Test
    fun phoneOnlyDataIsKeptInItsOwnDatabase() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "phone-data.db").path}", Properties())
        PhoneDataDatabase.Schema.create(driver)
        val phone = SqlPhoneStore(driver)
        val phoneList =
            OwnList(
                "phone:1",
                Kept.Phone,
                "Picnic spots",
                listOf("geo:1,2", "https://www.openstreetmap.org/node/1"),
                names = mapOf("geo:1,2" to "Lake"),
                points = mapOf("https://www.openstreetmap.org/node/1" to GeoPoint(47.37159, 8.54531)),
            )

        phone.save(PhoneSaved("geo:1,2", "Lake", 10))
        phone.save(PhoneSaved("geo:3,4", null, 20, summary = "Hottingen, Zürich", summaryPartial = true))
        phone.save(PhoneSaved("https://www.openstreetmap.org/node/1", "Schober", 30, GeoPoint(47.37159, 8.54531), "Café · Napfgasse 4"))
        phone.putList(phoneList)
        phone.unsave("geo:1,2")
        phone.putPointPlace("geo:3,4")
        phone.putPointPlace("geo:5,6")
        phone.deletePointPlace("geo:5,6")
        phone.putHiddenOverture("ov-1")
        phone.putHiddenOverture("ov-2")
        phone.deleteHiddenOverture("ov-2")
        assertFalse(phone.flag(PUBLIC_WRITES_EXPLAINED))
        phone.setFlag(PUBLIC_WRITES_EXPLAINED)

        val reopened = SqlPhoneStore(driver)
        val read = reopened.read()
        assertEquals(
            listOf(
                PhoneSaved("https://www.openstreetmap.org/node/1", "Schober", 30, GeoPoint(47.37159, 8.54531), "Café · Napfgasse 4"),
                PhoneSaved("geo:3,4", null, 20, summary = "Hottingen, Zürich", summaryPartial = true),
            ),
            read.saved,
        )
        assertEquals(listOf(phoneList), read.lists)
        assertEquals(setOf("geo:3,4"), read.pointPlaces)
        assertEquals(setOf("ov-1"), read.hiddenOverture)
        assertTrue(reopened.flag(PUBLIC_WRITES_EXPLAINED))
    }

    @Test
    fun aPhoneCollectionStoredBeforeCollectionsKeptPointsReadsWithNone() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "phone-data.db").path}", Properties())
        PhoneDataDatabase.Schema.create(driver)
        PhoneDataDatabase(driver).phoneDataQueries.putList(
            "phone:1",
            """{"uri":"phone:1","kept":"Phone","name":"Picnic spots","items":["geo:1,2"],"names":{"geo:1,2":"Lake"}}""",
        )

        assertEquals(
            listOf(OwnList("phone:1", Kept.Phone, "Picnic spots", listOf("geo:1,2"), names = mapOf("geo:1,2" to "Lake"))),
            SqlPhoneStore(driver).read().lists,
        )
    }

    @Test
    fun aVersionOnePhoneStoreKeepsItsSavedPlacesAndGainsPointsAndPointPlaces() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "old-phone.db").path}", Properties())
        // The schema the first released phone store had.
        listOf(
            "CREATE TABLE saved_place (place TEXT NOT NULL PRIMARY KEY, name TEXT, saved_at INTEGER NOT NULL)",
            "CREATE TABLE phone_list (uri TEXT NOT NULL PRIMARY KEY, list TEXT NOT NULL)",
            "CREATE TABLE flag (name TEXT NOT NULL PRIMARY KEY)",
            "INSERT INTO saved_place VALUES ('https://www.openstreetmap.org/node/1', 'Schober', 10)",
        ).forEach { driver.execute(null, it, 0) }
        assertEquals(5L, PhoneDataDatabase.Schema.version)

        PhoneDataDatabase.Schema.migrate(driver, 1, PhoneDataDatabase.Schema.version)

        val phone = SqlPhoneStore(driver)
        assertEquals(listOf(PhoneSaved("https://www.openstreetmap.org/node/1", "Schober", 10)), phone.read().saved)
        phone.save(PhoneSaved("geo:3,4", null, 20, GeoPoint(3.0, 4.0)))
        assertEquals(
            GeoPoint(3.0, 4.0),
            phone
                .read()
                .saved
                .first()
                .point,
        )
        phone.putPointPlace("geo:3,4")
        assertEquals(setOf("geo:3,4"), phone.read().pointPlaces)
    }

    @Test
    fun aVersionThreePhoneStoreKeepsItsSavedPlacesAndPointPlacesAndGainsSummaries() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v3-phone.db").path}", Properties())
        // The schema before saved places had summaries: version 1's tables plus 1.sqm and 2.sqm.
        listOf(
            "CREATE TABLE saved_place (place TEXT NOT NULL PRIMARY KEY, name TEXT, saved_at INTEGER NOT NULL, lat REAL, lon REAL)",
            "CREATE TABLE phone_list (uri TEXT NOT NULL PRIMARY KEY, list TEXT NOT NULL)",
            "CREATE TABLE flag (name TEXT NOT NULL PRIMARY KEY)",
            "CREATE TABLE point_place (place TEXT NOT NULL PRIMARY KEY)",
            "INSERT INTO saved_place VALUES ('https://www.openstreetmap.org/node/1', 'Schober', 10, 47.37159, 8.54531)",
            "INSERT INTO point_place VALUES ('geo:3,4')",
        ).forEach { driver.execute(null, it, 0) }

        PhoneDataDatabase.Schema.migrate(driver, 3, PhoneDataDatabase.Schema.version)

        val phone = SqlPhoneStore(driver)
        assertEquals(
            listOf(PhoneSaved("https://www.openstreetmap.org/node/1", "Schober", 10, GeoPoint(47.37159, 8.54531))),
            phone.read().saved,
        )
        assertEquals(setOf("geo:3,4"), phone.read().pointPlaces)
        phone.save(
            PhoneSaved("https://www.openstreetmap.org/node/1", "Schober", 10, GeoPoint(47.37159, 8.54531), "Café", summaryPartial = true),
        )
        assertEquals(
            PhoneSaved("https://www.openstreetmap.org/node/1", "Schober", 10, GeoPoint(47.37159, 8.54531), "Café", summaryPartial = true),
            phone.read().saved.single(),
        )
        phone.putHiddenOverture("ov-migrated")
        assertEquals(setOf("ov-migrated"), SqlPhoneStore(driver).read().hiddenOverture)
    }

    @Test
    fun enqueueAllCommitsTogetherAndRollsBackWholeTransactionWhenSecondInsertFails() {
        val driver = accountDb()
        val store = SqlWriteStore(driver)
        val review =
            WriteOp.TypedPost(
                place = "https://www.openstreetmap.org/node/1",
                draft = TypedDraft.Rating(10, "Great"),
                at = 10L,
                path = "/pub/social/v1/posts/R",
                uri = "pubky://x/r",
                json = "{}",
            )
        driver.execute(
            null,
            """
            CREATE TRIGGER fail_second_outbox BEFORE INSERT ON outbox
            WHEN (SELECT COUNT(*) FROM outbox) >= 1
            BEGIN
                SELECT RAISE(ABORT, 'disk full');
            END;
            """.trimIndent(),
            0,
        )

        val failure = runCatching { store.enqueueAll(listOf(review, photo)) }.exceptionOrNull()
        assertTrue(failure != null)
        assertTrue(store.queue().isEmpty(), "failed second insert rolls back the first op too")

        driver.execute(null, "DROP TRIGGER fail_second_outbox;", 0)
        val queued = store.enqueueAll(listOf(review, photo))
        assertEquals(2, queued.size)
        assertEquals(queued, store.queue())
    }

    @Test
    fun oldFormatTypedPostInOutboxDecodesAsRetiredInsteadOfStalling() {
        val driver = accountDb()
        val queries =
            to.pubky.maps.cache.db
                .CacheDatabase(driver)
                .cacheQueries
        val oldReview =
            """
            {"type":"typed_post","place":"https://www.openstreetmap.org/node/1","draft":{"type":"review","rating":4},
            "at":10,"path":"/pub/maps/v1/posts/A/A.json","uri":"pubky://x/pub/maps/v1/posts/A","json":"{}"}
            """.trimIndent().replace("\n", "")
        val oldCondition =
            """
            {"type":"typed_post","place":"https://www.openstreetmap.org/node/1",
            "draft":{"type":"condition","about":"Water","state":"Dry"},
            "at":11,"path":"/pub/maps/v1/posts/B/B.json","uri":"pubky://x/pub/maps/v1/posts/B","json":"{}"}
            """.trimIndent().replace("\n", "")
        queries.putOutbox(oldReview)
        queries.putOutbox(oldCondition)
        val queued = SqlWriteStore(driver).queue().map { it.op }
        assertEquals(2, queued.size)
        assertTrue(queued.all { it is WriteOp.RetiredTypedPost })
        assertEquals("Review", (queued[0] as WriteOp.RetiredTypedPost).label)
        assertEquals("Condition", (queued[1] as WriteOp.RetiredTypedPost).label)
    }

    @Test
    fun deleteListRemovesCollectionFromPhoneAndAccountStore() {
        val accountDriver = accountDb()
        val writeStore = SqlWriteStore(accountDriver)
        writeStore.replaceLists(private = false, listOf(list))
        writeStore.replaceLists(private = true, listOf(privateList))
        writeStore.deleteList(list.uri)
        assertEquals(listOf(privateList), writeStore.lists())

        val phoneDriver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "phone-delete.db").path}", Properties())
        PhoneDataDatabase.Schema.create(phoneDriver)
        val phoneStore = SqlPhoneStore(phoneDriver)
        val phoneList = OwnList("phone:1", Kept.Phone, "Walks", listOf("geo:1,2"))
        val otherPhoneList = OwnList("phone:2", Kept.Phone, "Cafés", emptyList())
        phoneStore.putList(phoneList)
        phoneStore.putList(otherPhoneList)
        phoneStore.deleteList(phoneList.uri)
        assertEquals(listOf(otherPhoneList), phoneStore.read().lists)
    }

    @Test
    fun ownPostsAreCachedReplacedAndClearedOnSignOut() {
        val driver = accountDb()
        val store = SqlWriteStore(driver)
        val cache = SqlAccountCache(driver)
        cache.begin(USER)

        val note =
            CachedOwnPost(
                uri = "pubky://$USER/pub/social/v1/posts/0034B",
                place = "https://www.openstreetmap.org/node/1",
                kind = "note",
                text = "Sunny terrace",
                at = 200L,
            )
        val photo =
            CachedOwnPost(
                uri = "pubky://$USER/pub/social/v1/posts/0034A",
                place = "geo:47.37,8.54",
                kind = "image",
                text = "",
                at = 100L,
                attachments = listOf("pubky://$USER/pub/social/v1/files/F1.jpg"),
                attachmentAlts = listOf("Front view"),
            )
        store.replacePosts(listOf(photo, note))
        assertEquals(listOf(note, photo), store.posts())

        val added = note.copy(uri = "pubky://$USER/pub/social/v1/posts/0034C", text = "Added later", at = 300L)
        store.putPost(added)
        assertEquals(listOf(added, note, photo), store.posts())

        store.deletePost(added.uri)
        assertEquals(listOf(note, photo), store.posts())
        store.putPost(added)

        cache.replace(CachedAccount(USER, "Ada", 1, emptyList(), emptyList()))
        assertEquals(3, store.posts().size, "an account refresh keeps cached posts")

        cache.clear()
        assertEquals(emptyList(), store.posts(), "sign-out deletes cached posts")
    }

    @Test
    fun aVersionEightAccountCacheMigratesToOwnPostsAndRescansPublicOtherPosts() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v8-account.db").path}", Properties())
        listOf(
            "CREATE TABLE account (public_key TEXT NOT NULL PRIMARY KEY, name TEXT, refreshed_at INTEGER)",
            "CREATE TABLE tag (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, label TEXT NOT NULL, created_at INTEGER NOT NULL)",
            "CREATE TABLE other_tag (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)",
            "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, saved_at INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE not_place_page (uri TEXT NOT NULL PRIMARY KEY, answered_at INTEGER NOT NULL)",
            "CREATE TABLE outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, op TEXT NOT NULL)",
            "CREATE TABLE own_list (uri TEXT NOT NULL PRIMARY KEY, private INTEGER NOT NULL, list TEXT NOT NULL)",
            "CREATE TABLE other_post (private INTEGER NOT NULL, id TEXT NOT NULL, PRIMARY KEY (private, id))",
            "CREATE TABLE place_label (place TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL)",
            "CREATE TABLE nameless_place (place TEXT NOT NULL PRIMARY KEY, answered_at INTEGER NOT NULL)",
            "CREATE TABLE place_point (place TEXT NOT NULL PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL)",
            "CREATE TABLE place_summary (place TEXT NOT NULL PRIMARY KEY, summary TEXT NOT NULL, partial INTEGER NOT NULL DEFAULT 0)",
            "INSERT INTO other_post VALUES (0, 'pub-old-post')",
            "INSERT INTO other_post VALUES (1, 'priv-old-post')",
        ).forEach { driver.execute(null, it, 0) }
        assertEquals(14L, CacheDatabase.Schema.version)

        CacheDatabase.Schema.migrate(driver, 8, CacheDatabase.Schema.version)

        val store = SqlWriteStore(driver)
        assertEquals(emptyList(), store.otherPosts(false), "public other_post rows clear once so earlier place posts get scanned")
        assertEquals(listOf("priv-old-post"), store.otherPosts(true))
        val post = CachedOwnPost("pubky://$USER/pub/social/v1/posts/0034B", "geo:1,2", "note", "Migrated", 50L)
        store.putPost(post)
        assertEquals(listOf(post), store.posts())

        val rating = OwnTypedPost("geo:1,2", TypedDraft.Rating(5, "Great"), 60L, uri = "pubky://$USER/pub/social/v1/posts/0034R")
        store.putRating(rating)
        assertEquals(listOf(rating), store.ratings())

        val cover = "pubky://$USER/priv/pubky.maps/covers/old.jpg"
        store.putPendingCoverDelete(cover)
        assertEquals(setOf(cover), store.pendingCoverDeletes())
        store.deletePendingCoverDelete(cover)
        assertTrue(store.pendingCoverDeletes().isEmpty())

        store.putPendingCoverDelete(cover)
        SqlAccountCache(driver).clear()
        assertTrue(store.pendingCoverDeletes().isEmpty(), "sign-out clears pending cover deletes")
    }

    @Test
    fun aVersionTenAccountCacheMigratesToPendingCoverDeletes() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v10-account.db").path}", Properties())
        listOf(
            "CREATE TABLE account (public_key TEXT NOT NULL PRIMARY KEY, name TEXT, refreshed_at INTEGER)",
            "CREATE TABLE tag (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, label TEXT NOT NULL, created_at INTEGER NOT NULL)",
            "CREATE TABLE other_tag (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)",
            "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, saved_at INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE not_place_page (uri TEXT NOT NULL PRIMARY KEY, answered_at INTEGER NOT NULL)",
            "CREATE TABLE outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, op TEXT NOT NULL)",
            "CREATE TABLE own_list (uri TEXT NOT NULL PRIMARY KEY, private INTEGER NOT NULL, list TEXT NOT NULL)",
            "CREATE TABLE other_post (private INTEGER NOT NULL, id TEXT NOT NULL, PRIMARY KEY (private, id))",
            "CREATE TABLE own_post (uri TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, kind TEXT NOT NULL, text TEXT NOT NULL, at INTEGER NOT NULL, attachments TEXT NOT NULL)",
            "CREATE TABLE own_rating (uri TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, rating INTEGER NOT NULL, text TEXT, created_at INTEGER NOT NULL)",
            "CREATE TABLE place_label (place TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL)",
            "CREATE TABLE nameless_place (place TEXT NOT NULL PRIMARY KEY, answered_at INTEGER NOT NULL)",
            "CREATE TABLE place_point (place TEXT NOT NULL PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL)",
            "CREATE TABLE place_summary (place TEXT NOT NULL PRIMARY KEY, summary TEXT NOT NULL, partial INTEGER NOT NULL DEFAULT 0)",
            "INSERT INTO own_rating VALUES ('pubky://$USER/pub/social/v1/posts/0034R', 'geo:1,2', 4, 'Nice', 60)",
        ).forEach { driver.execute(null, it, 0) }
        assertEquals(14L, CacheDatabase.Schema.version)

        CacheDatabase.Schema.migrate(driver, 10, CacheDatabase.Schema.version)

        val store = SqlWriteStore(driver)
        assertEquals(1, store.ratings().size, "existing ratings survive v10 -> v12 migration")
        val cover = "pubky://$USER/priv/pubky.maps/covers/migrated.jpg"
        store.putPendingCoverDelete(cover)
        assertEquals(setOf(cover), store.pendingCoverDeletes())
    }

    @Test
    fun aVersionElevenAccountCacheMigratesToOwnPostAttachmentAlts() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v11-account.db").path}", Properties())
        listOf(
            "CREATE TABLE account (public_key TEXT NOT NULL PRIMARY KEY, name TEXT, refreshed_at INTEGER)",
            "CREATE TABLE tag (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, label TEXT NOT NULL, created_at INTEGER NOT NULL)",
            "CREATE TABLE other_tag (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL)",
            "CREATE TABLE bookmark (path TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, saved_at INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE not_place_page (uri TEXT NOT NULL PRIMARY KEY, answered_at INTEGER NOT NULL)",
            "CREATE TABLE outbox (seq INTEGER PRIMARY KEY AUTOINCREMENT, op TEXT NOT NULL)",
            "CREATE TABLE own_list (uri TEXT NOT NULL PRIMARY KEY, private INTEGER NOT NULL, list TEXT NOT NULL)",
            "CREATE TABLE other_post (private INTEGER NOT NULL, id TEXT NOT NULL, PRIMARY KEY (private, id))",
            "CREATE TABLE own_post (uri TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, kind TEXT NOT NULL, text TEXT NOT NULL, at INTEGER NOT NULL, attachments TEXT NOT NULL)",
            "CREATE TABLE own_rating (uri TEXT NOT NULL PRIMARY KEY, place TEXT NOT NULL, rating INTEGER NOT NULL, text TEXT, created_at INTEGER NOT NULL)",
            "CREATE TABLE place_label (place TEXT NOT NULL PRIMARY KEY, name TEXT NOT NULL)",
            "CREATE TABLE nameless_place (place TEXT NOT NULL PRIMARY KEY, answered_at INTEGER NOT NULL)",
            "CREATE TABLE place_point (place TEXT NOT NULL PRIMARY KEY, lat REAL NOT NULL, lon REAL NOT NULL)",
            "CREATE TABLE place_summary (place TEXT NOT NULL PRIMARY KEY, summary TEXT NOT NULL, partial INTEGER NOT NULL DEFAULT 0)",
            "CREATE TABLE pending_cover_delete (uri TEXT NOT NULL PRIMARY KEY)",
            "INSERT INTO own_post VALUES ('pubky://$USER/pub/social/v1/posts/0034P', 'geo:1,2', 'image', 'Lake', 80, '[\"pubky://$USER/pub/social/v1/files/F1.jpg\"]')",
        ).forEach { driver.execute(null, it, 0) }
        assertEquals(14L, CacheDatabase.Schema.version)

        CacheDatabase.Schema.migrate(driver, 11, CacheDatabase.Schema.version)

        val store = SqlWriteStore(driver)
        val migrated = store.posts().single()
        assertEquals("Lake", migrated.text)
        assertEquals(emptyList(), migrated.attachmentAlts)
        val withAlts = migrated.copy(attachmentAlts = listOf("Sunset on water"))
        store.putPost(withAlts)
        assertEquals(listOf("Sunset on water"), store.posts().single().attachmentAlts)
    }

    @Test
    fun aVersionTwelveAccountCacheMigratesToPostConfirmations() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v12-account.db").path}", Properties())
        CacheDatabase.Schema.create(driver)
        driver.execute(null, "DROP TABLE post_tag", 0)
        driver.execute(null, "DROP TABLE account_flag", 0)
        driver.execute(null, "INSERT INTO account VALUES ('$USER', 'Ada', 7)", 0)
        driver.execute(null, "INSERT INTO tag VALUES ('/pub/social/v1/tags/a.json', 'geo:47.1,8.5', 'bench', 10)", 0)
        driver.execute(
            null,
            "INSERT INTO other_tag VALUES ('/pub/social/v1/tags/p1.json', 'pubky://$USER/pub/maps/v1/posts/0034GTJ9NFM00')",
            0,
        )
        driver.execute(
            null,
            "INSERT INTO other_tag VALUES ('/pub/social/v1/tags/o1.json', 'pubky://$USER/pub/pubky.app/posts/0034A0000001')",
            0,
        )
        assertEquals(14L, CacheDatabase.Schema.version)

        CacheDatabase.Schema.migrate(driver, 12, CacheDatabase.Schema.version)

        val cache = SqlAccountCache(driver)
        val migrated = cache.read()!!
        assertEquals(listOf("bench"), migrated.tags.map { it.label })
        assertEquals(emptyList(), migrated.postTags)
        assertEquals(
            mapOf("/pub/social/v1/tags/o1.json" to "pubky://$USER/pub/pubky.app/posts/0034A0000001"),
            migrated.otherTags,
        )
        val postTag =
            to.pubky.maps.cache.CachedTag(
                "/pub/social/v1/tags/p1.json",
                "pubky://$USER/pub/maps/v1/posts/0034GTJ9NFM00",
                "still-there",
                20,
            )
        cache.replace(migrated.copy(postTags = listOf(postTag)))
        assertEquals(listOf(postTag), cache.read()!!.postTags)
        driver.close()
    }

    @Test
    fun aVersionThirteenAccountCacheMigratesToAccountFlags() {
        val driver = JdbcSqliteDriver("jdbc:sqlite:${File(dir, "v13-account.db").path}", Properties())
        CacheDatabase.Schema.create(driver)
        driver.execute(null, "DROP TABLE account_flag", 0)
        driver.execute(null, "INSERT INTO account VALUES ('$USER', 'Ada', 7)", 0)
        assertEquals(14L, CacheDatabase.Schema.version)

        CacheDatabase.Schema.migrate(driver, 13, CacheDatabase.Schema.version)

        val store = SqlWriteStore(driver)
        assertEquals(false, store.hasPrivateRoutes())
        store.setHasPrivateRoutes(true)
        assertEquals(true, store.hasPrivateRoutes())
        assertEquals(false, store.privateRoutesCheckDue())
        store.setPrivateRoutesCheckDue(true)
        assertEquals(true, store.privateRoutesCheckDue())
        assertEquals(true, store.hasPrivateRoutes(), "the check is a flag of its own")
        SqlAccountCache(driver).clear()
        assertEquals(false, store.hasPrivateRoutes(), "sign-out clears account flags")
        assertEquals(false, store.privateRoutesCheckDue(), "sign-out clears the due check too")
        driver.close()
    }
}
