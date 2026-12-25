package to.pubky.maps.place

import app.cash.sqldelight.driver.jdbc.sqlite.JdbcSqliteDriver
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import to.pubky.maps.TestClock
import to.pubky.maps.links.OsmId
import to.pubky.maps.links.OsmType
import to.pubky.maps.place.db.PlaceCacheDatabase
import java.io.File
import java.nio.file.Files
import java.util.Properties
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertNull

/** The place cache on this machine's SQLite (the app uses Android's), as the place page writes it. */
class SqlPlaceCacheTest {
    private val dir: File = Files.createTempDirectory("place-cache").toFile()
    private val driver =
        JdbcSqliteDriver("jdbc:sqlite:${File(dir, "place-cache.db").path}", Properties()).also { PlaceCacheDatabase.Schema.create(it) }

    @AfterTest
    fun cleanUp() {
        driver.close()
        dir.deleteRecursively()
    }

    private val schober =
        PlaceRef(
            uri = FakePlaceData.SCHOBER,
            name = "Conditorei schober",
            point = null,
            osm = OsmId(OsmType.Node, 270803095),
            source = PlaceSource.Pinakes,
        )

    @Test
    fun aPageJustOpenedWithKeptTagsIsTheNewestCopyNotTheFirstToGo() =
        runTest {
            // Room for one place: another one, saved before the Schober is opened.
            val cache = SqlPlaceCache(driver, kept = 1)
            cache.write(PlaceSnapshot(uri = "geo:47.1,8.5", savedAt = 2_000))
            val pages =
                PlacePageController(
                    data = FakePlaceData().apply { nexusDown = true },
                    cache = cache,
                    scope = this,
                    kept = KeptSchober(fetchedAt = 1_000),
                    clock = TestClock(3_000),
                    io = StandardTestDispatcher(testScheduler),
                )
            pages.open(schober)
            advanceUntilIdle()
            // Its tags are the area's of 1,000; the copy itself is of 3,000, so the older place goes.
            val saved = assertNotNull(cache.read(FakePlaceData.SCHOBER))
            assertEquals(listOf("kept"), saved.social?.tags?.map { it.label })
            assertEquals(3_000, saved.savedAt)
            assertEquals(1_000, saved.socialAt)
            assertNull(cache.read("geo:47.1,8.5"))
        }

    @Test
    fun wikipediaAndWikivoyageSummariesRoundTripThroughSqlite() =
        runTest {
            val cache = SqlPlaceCache(driver)
            val summary =
                WikipediaSummary(
                    extract = "Das Kunsthaus Zürich ist ein Kunstmuseum.",
                    url = "https://de.wikipedia.org/wiki/Kunsthaus_Z%C3%BCrich",
                    lang = "de",
                    title = "Kunsthaus Zürich",
                    wikibaseItem = "Q685038",
                )
            val voyage =
                WikipediaSummary(
                    extract = "Zürich ist die grösste Stadt der Schweiz.",
                    url = "https://de.wikivoyage.org/wiki/Z%C3%BCrich",
                    lang = "de",
                    title = "Zürich",
                )
            val reviews =
                listOf(
                    MangroveReview(
                        signature = "JHn1RdZrcsQe",
                        subject = "geo:47.369829,8.5207027?q=Famiglia%20Tremonte&u=30",
                        author = "mokeol",
                        rating = 80,
                        opinion = "Gute Sandwiches",
                        writtenAtMillis = 1_797_968_920_000L,
                        license = "CC-BY-4.0",
                        images = listOf(MangroveReviewImage("https://files.mangrove.reviews/photo.jpg", "Sandwich")),
                    ),
                )
            cache.write(
                PlaceSnapshot(
                    uri = FakePlaceData.SCHOBER,
                    savedAt = 12_000,
                    wikipedia = summary,
                    wikipediaAt = 9_000,
                    wikivoyage = voyage,
                    wikivoyageAt = 8_000,
                    mangroveReviews = reviews,
                    mangroveAt = 7_500,
                    websitePreview =
                        WebsitePreview(
                            url = "https://www.schweizerhof-luzern.ch/",
                            siteName = "Hotel Schweizerhof Luzern",
                            text = "Five-star hotel on Lake Lucerne.",
                            imageUrl = "https://www.schweizerhof-luzern.ch/hero.jpg",
                        ),
                ),
            )
            val read = assertNotNull(cache.read(FakePlaceData.SCHOBER))
            assertEquals(summary, read.wikipedia)
            assertEquals(9_000, read.wikipediaAt)
            assertEquals(voyage, read.wikivoyage)
            assertEquals(8_000, read.wikivoyageAt)
            assertEquals(reviews, read.mangroveReviews)
            assertEquals(7_500, read.mangroveAt)
            assertEquals("Hotel Schweizerhof Luzern", read.websitePreview?.siteName)
            assertEquals("https://www.schweizerhof-luzern.ch/hero.jpg", read.websitePreview?.imageUrl)
        }
}
