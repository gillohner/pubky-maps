package to.pubky.maps.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withTimeoutOrNull
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.CachedBookmark
import to.pubky.maps.cache.CachedTag
import to.pubky.maps.cache.NotPlacePages
import to.pubky.maps.place.CollectionRefs
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlacesPage
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlaceFixtures
import to.pubky.maps.place.PlaceList
import to.pubky.maps.place.PlacePerson
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.parsePinakesCard
import to.pubky.maps.place.parsePinakesCards
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.write.CardName
import to.pubky.maps.write.readNames
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds

internal const val MUSEUM = "https://www.kunsthaus.ch/"
internal const val ARTICLE = "https://blog.example.org/an-article"
internal const val UNANSWERED = "https://down.example.org/"
private const val NEWS = "https://news.example.org/today"

/**
 * Web pages are those starting with https:// that are no OpenStreetMap link; [answers] by page, the
 * rest no place. An answer given is kept, as Pinakes' are.
 */
internal class FakeWebPagePlaces(
    /** Changed by a test as another Pinakes server list would answer. */
    var answers: Map<String, Boolean?> = mapOf(MUSEUM to true, ARTICLE to false, UNANSWERED to null),
    /** Pages whose answer never comes. */
    private val hanging: Set<String> = emptySet(),
    /** How long each answer takes. */
    private val answerTime: Duration = Duration.ZERO,
    /** The answers held before anything is asked, as after a restart. */
    before: Map<String, PageAnswer> = emptyMap(),
) : WebPagePlaces {
    val asked = mutableListOf<String>()

    /** Pages whose answer came, in order. */
    val answered = mutableListOf<String>()
    private val given = HashMap(before)

    override fun needsCard(target: String): Boolean = target.startsWith("https://") && "openstreetmap.org" !in target

    /** When set, [known] reads its answer and then waits for this: a refresh held after it read the answers. */
    var knownGate: CompletableDeferred<Unit>? = null

    override suspend fun known(uri: String): PageAnswer? {
        val answer = given[uri]
        knownGate?.await()
        return answer
    }

    /** How often [forget] was called. */
    var forgotten = 0

    override suspend fun forget() {
        forgotten++
        given.clear()
    }

    /** How often [askAgain] was called. */
    var askedAgain = 0

    override suspend fun askAgain() {
        askedAgain++
        given.entries.removeAll { it.value == PageAnswer.Place }
        given.entries.forEach { it.setValue(PageAnswer.NotPlaceToAskAgain) }
    }

    override suspend fun isPlace(uri: String): Boolean? {
        asked += uri
        if (uri in hanging) awaitCancellation()
        delay(answerTime)
        val place = if (uri in answers) answers[uri] else false
        answered += uri
        if (place != null) given[uri] = if (place) PageAnswer.Place else PageAnswer.NotPlace
        return place
    }

    /** How often [save] was called. */
    var saved = 0

    override suspend fun save() {
        saved++
    }
}

/** [NotPlacePages] in memory; it fails every call while [failure] is set, as a full or locked database. */
internal class MemoryNotPlacePages(
    val pages: MutableMap<String, Long> = mutableMapOf(),
) : NotPlacePages {
    var failure: Exception? = null
    var reads = 0

    /** Each [write]'s pages, answered no place and place, in order. */
    val writes = mutableListOf<Pair<Set<String>, Set<String>>>()

    override fun read(since: Long): Map<String, Long> {
        failure?.let { throw it }
        reads++
        pages.values.removeAll { it < since }
        return pages.toMap()
    }

    override fun write(
        notPlaces: Map<String, Long>,
        places: Set<String>,
    ) {
        failure?.let { throw it }
        writes += notPlaces.keys to places
        pages += notPlaces
        pages -= places
    }

    override fun clear() {
        failure?.let { throw it }
        pages.clear()
    }
}

/** What a refresh keeps of [account]: the kept answers applied, then the other pages asked about. */
internal suspend fun placesOnly(
    account: CachedAccount,
    places: WebPagePlaces,
): CachedAccount {
    val known = withKnownPlaces(account, places)
    return known.answered(known.account, notPlaces(known.unchecked, places, known.askedAgain))
}

class WebPagePlacesTest {
    private fun account(vararg places: String) =
        CachedAccount(
            publicKey = USER,
            name = null,
            refreshedAt = 0,
            tags = emptyList(),
            bookmarks = places.mapIndexed { i, place -> CachedBookmark("/priv/social/v1/bookmarks/$i", place) },
        )

    @Test
    fun aBookmarkedWebPageIsKeptOnlyWhenPinakesDoesNotSayItIsNoPlace() =
        runTest {
            val places = FakeWebPagePlaces()
            val osm = "https://www.openstreetmap.org/node/1"

            val kept = placesOnly(account("geo:47.1,8.5", osm, MUSEUM, ARTICLE, UNANSWERED), places)

            assertEquals(listOf("geo:47.1,8.5", osm, MUSEUM, UNANSWERED), kept.bookmarks.map { it.place })
            assertEquals(setOf(MUSEUM, ARTICLE, UNANSWERED), places.asked.toSet())
            assertEquals(3, places.asked.size, "map links are never asked about")
        }

    private fun tagged(
        account: CachedAccount,
        vararg places: String,
    ) = account.copy(tags = places.mapIndexed { i, place -> CachedTag("/pub/social/v1/tags/$i.json", place, "t$i", i.toLong()) })

    @Test
    fun aTaggedWebPageIsKeptOnlyWhenPinakesDoesNotSayItIsNoPlace() =
        runTest {
            val places = FakeWebPagePlaces()
            val osm = "https://www.openstreetmap.org/node/1"

            val kept = placesOnly(tagged(account(), "geo:47.1,8.5", osm, MUSEUM, ARTICLE, UNANSWERED), places)

            assertEquals(listOf("geo:47.1,8.5", osm, MUSEUM, UNANSWERED), kept.tags.map { it.place })
            assertEquals(listOf(MUSEUM, ARTICLE, UNANSWERED), places.asked, "map links are never asked about")
        }

    @Test
    fun aPageBookmarkedAndTaggedIsAskedAboutOnceAndBothAreLeftOut() =
        runTest {
            val places = FakeWebPagePlaces()

            val kept = placesOnly(tagged(account(ARTICLE, MUSEUM), MUSEUM, ARTICLE, ARTICLE, UNANSWERED), places)

            assertEquals(listOf(MUSEUM), kept.bookmarks.map { it.place })
            assertEquals(listOf(MUSEUM, UNANSWERED), kept.tags.map { it.place })
            assertEquals(listOf(ARTICLE, MUSEUM, UNANSWERED), places.asked, "bookmarked pages first, then tagged ones")
        }

    @Test
    fun keptAnswersLeaveOutTagsWithoutAsking() =
        runTest {
            val places = FakeWebPagePlaces()
            placesOnly(account(MUSEUM, ARTICLE), places)
            places.asked.clear()

            val known = withKnownPlaces(tagged(account(), ARTICLE, MUSEUM, UNANSWERED), places)

            assertEquals(listOf(MUSEUM, UNANSWERED), known.account.tags.map { it.place })
            assertEquals(listOf(UNANSWERED), known.unchecked)
            assertEquals(emptyList(), places.asked)
        }

    @Test
    fun theChecksOfOneRefreshCountBookmarkedAndTaggedPagesTogether() =
        runTest {
            val bookmarked = List(MAX_PAGE_CHECKS - 2) { "https://example.org/b$it" }
            val tagged = List(5) { "https://example.org/t$it" }
            val places = FakeWebPagePlaces(answers = emptyMap())

            val known = withKnownPlaces(tagged(account(*bookmarked.toTypedArray()), *tagged.toTypedArray()), places)

            assertEquals(bookmarked + tagged.take(2), known.unchecked)
        }

    @Test
    fun aPageBookmarkedTwiceIsAskedAboutOnce() =
        runTest {
            val places = FakeWebPagePlaces()

            val kept = placesOnly(account(ARTICLE, MUSEUM, ARTICLE), places)

            assertEquals(listOf(MUSEUM), kept.bookmarks.map { it.place })
            assertEquals(listOf(ARTICLE, MUSEUM), places.asked)
        }

    @Test
    fun anAccountWithoutWebPagesIsReturnedAsItIs() =
        runTest {
            val places = FakeWebPagePlaces()
            val account = account("geo:1,2")

            assertTrue(placesOnly(account, places) === account)
            assertTrue(withKnownPlaces(account, places).unchecked.isEmpty())
            assertEquals(emptyList(), places.asked)
        }

    @Test
    fun pagesPastTheChecksOfOneRefreshAreKept() =
        runTest {
            val pages = List(MAX_PAGE_CHECKS + 5) { "https://example.org/$it" }
            val places = FakeWebPagePlaces(answers = emptyMap())

            val kept = placesOnly(account(*pages.toTypedArray()), places)

            assertEquals(MAX_PAGE_CHECKS, places.asked.size)
            assertEquals(pages.drop(MAX_PAGE_CHECKS), kept.bookmarks.map { it.place })
        }

    @Test
    fun theNextRefreshAsksAboutThePagesPastTheChecksOfTheOneBefore() =
        runTest {
            val pages = List(MAX_PAGE_CHECKS + 5) { "https://example.org/$it" }
            val places = FakeWebPagePlaces(answers = mapOf(pages[0] to true))
            val account = account(*pages.toTypedArray())

            placesOnly(account, places)
            val second = placesOnly(account, places)

            assertEquals(pages, places.asked, "each page asked once, the kept answers not again")
            assertEquals(listOf(pages[0]), second.bookmarks.map { it.place })
        }

    @Test
    fun keptAnswersApplyWithoutAsking() =
        runTest {
            val places = FakeWebPagePlaces()
            placesOnly(account(MUSEUM, ARTICLE), places)
            places.asked.clear()

            val known = withKnownPlaces(account(ARTICLE, MUSEUM, UNANSWERED, "geo:1,2"), places)

            assertEquals(listOf(MUSEUM, UNANSWERED, "geo:1,2"), known.account.bookmarks.map { it.place })
            assertEquals(listOf(UNANSWERED), known.unchecked)
            assertEquals(emptyList(), places.asked)
        }

    @Test
    fun onceNoPinakesServerAnswersThePagesNotAskedYetAreKeptWithoutAsking() =
        runTest {
            val places = FakeWebPagePlaces(answers = mapOf(UNANSWERED to null))
            val later = List(10) { "https://example.org/$it" }

            val kept = placesOnly(account(UNANSWERED, *later.toTypedArray()), places)

            assertEquals(listOf(UNANSWERED) + later, kept.bookmarks.map { it.place })
            assertTrue(places.asked.size < 4, "at most the checks already running: ${places.asked}")
        }

    @Test
    fun pagesNotAnsweredWithinTheBudgetAreKeptAndTheRefreshGoesOn() =
        runTest {
            val places = FakeWebPagePlaces(hanging = setOf(UNANSWERED))

            val kept = placesOnly(account(UNANSWERED, ARTICLE, MUSEUM), places)

            assertEquals(listOf(UNANSWERED, MUSEUM), kept.bookmarks.map { it.place })
            assertEquals(CHECKS_BUDGET.inWholeMilliseconds, currentTime)
        }

    @Test
    fun aNotAPlaceAnswerIsAskedAgainAfterAnHourAPlaceAnswerIsNot() =
        runTest {
            val data = CardData()
            var clock = 0L
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { clock })

            assertNull(places.known(MUSEUM), "nothing asked yet")
            places.isPlace(MUSEUM)
            places.isPlace(ARTICLE)
            clock = 60 * 60 * 1000L - 1
            assertEquals(PageAnswer.Place, places.known(MUSEUM))
            assertEquals(PageAnswer.NotPlace, places.known(ARTICLE))
            places.isPlace(MUSEUM)
            places.isPlace(ARTICLE)
            assertEquals(listOf(MUSEUM, ARTICLE), data.asked)
            clock = 60 * 60 * 1000L
            assertEquals(PageAnswer.Place, places.known(MUSEUM))
            assertEquals(PageAnswer.NotPlaceToAskAgain, places.known(ARTICLE), "an hour old")
            places.isPlace(MUSEUM)
            places.isPlace(ARTICLE)
            assertEquals(listOf(MUSEUM, ARTICLE, ARTICLE), data.asked)
        }

    @Test
    fun aNotAPlaceAnswerIsRememberedAcrossARestartAndAskedAgainAfterAnHour() =
        runTest {
            val stored = MemoryNotPlacePages()
            val data = CardData()
            var clock = 0L
            val before = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { clock }, remembered = stored)
            before.isPlace(MUSEUM)
            before.isPlace(ARTICLE)
            before.save()
            assertEquals(mapOf(ARTICLE to 0L), stored.pages, "only the not-a-place answer is remembered")

            // The app starts again.
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { clock }, remembered = stored)
            clock = 60 * 60 * 1000L - 1
            assertNull(places.known(MUSEUM), "a place answer is asked again after a restart")
            assertEquals(PageAnswer.NotPlace, places.known(ARTICLE))
            assertEquals(false, places.isPlace(ARTICLE))
            assertEquals(listOf(MUSEUM, ARTICLE), data.asked, "not asked again within the hour")
            clock = 60 * 60 * 1000L
            assertEquals(PageAnswer.NotPlaceToAskAgain, places.known(ARTICLE), "an hour old")
            assertEquals(false, places.isPlace(ARTICLE))
            assertEquals(listOf(MUSEUM, ARTICLE, ARTICLE), data.asked)
            places.save()
            assertEquals(mapOf(ARTICLE to clock), stored.pages, "the new answer is remembered with its time")
            assertEquals(PageAnswer.NotPlace, places.known(ARTICLE))
            assertEquals(2, stored.reads, "read once per start")
        }

    @Test
    fun aRememberedPageThatIsAPlaceNowIsForgottenOnThePhone() =
        runTest {
            val stored = MemoryNotPlacePages(mutableMapOf(MUSEUM to 0L))
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 60 * 60 * 1000L }, remembered = stored)

            assertEquals(PageAnswer.NotPlaceToAskAgain, places.known(MUSEUM))
            assertEquals(true, places.isPlace(MUSEUM))
            places.save()

            assertEquals(PageAnswer.Place, places.known(MUSEUM))
            assertEquals(emptyMap(), stored.pages)
        }

    @Test
    fun aNotAPlaceAnswerIsRememberedForThirtyDays() =
        runTest {
            val days = 24 * 60 * 60 * 1000L
            val stored = MemoryNotPlacePages(mutableMapOf(ARTICLE to 0L, UNANSWERED to 1L))
            val places = PinakesWebPagePlaces(rule = { true }, data = { CardData() }, now = { 30 * days + 1 }, remembered = stored)

            assertNull(places.known(ARTICLE), "over 30 days old")
            assertEquals(PageAnswer.NotPlaceToAskAgain, places.known(UNANSWERED), "30 days old")
            assertEquals(mapOf(UNANSWERED to 1L), stored.pages, "the old one is deleted")
        }

    @Test
    fun aDiskThatFailsLeavesTheAnswersInMemory() =
        runTest {
            val stored = MemoryNotPlacePages(mutableMapOf(MUSEUM to 0L)).apply { failure = IllegalStateException("disk full") }
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L }, remembered = stored)

            assertNull(places.known(MUSEUM), "nothing could be read")
            assertEquals(false, places.isPlace(ARTICLE))
            places.save()
            assertEquals(PageAnswer.NotPlace, places.known(ARTICLE))
            assertEquals(mapOf(MUSEUM to 0L), stored.pages)
        }

    @Test
    fun theAnswersOfARoundOfChecksAreWrittenInOneGoOnceTheChecksEnd() =
        runTest {
            val unknown = "https://unknown.example.org/"
            val stored = MemoryNotPlacePages(mutableMapOf(MUSEUM to 0L))
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 60 * 60 * 1000L }, remembered = stored)
            val pages = listOf(MUSEUM, ARTICLE, unknown, "https://news.example.org/a-story")

            val checks = async { notPlaces(pages, places, hidden = setOf(MUSEUM)) }
            advanceTimeBy(1500)
            assertEquals(PageAnswer.NotPlace, places.known(ARTICLE), "three answered")
            assertEquals(emptyList(), stored.writes, "nothing written while checks run")

            assertEquals(setOf(ARTICLE, unknown, "https://news.example.org/a-story"), checks.await())
            assertEquals(listOf(setOf(ARTICLE, unknown, "https://news.example.org/a-story") to setOf(MUSEUM)), stored.writes)
            assertEquals(setOf(ARTICLE, unknown, "https://news.example.org/a-story"), stored.pages.keys, "the museum is a place now")
            notPlaces(listOf(ARTICLE), places)
            assertEquals(1, stored.writes.size, "a round without new answers writes nothing")
        }

    @Test
    fun checksCancelledByANewRefreshStillWriteTheAnswersTheyGot() =
        runTest {
            val stored = MemoryNotPlacePages()
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L }, remembered = stored)
            val pages = listOf(ARTICLE, "https://news.example.org/1", "https://news.example.org/2", "https://news.example.org/3")

            assertNull(withTimeoutOrNull(1500) { notPlaces(pages, places) })

            assertEquals(setOf(ARTICLE, "https://news.example.org/1", "https://news.example.org/2"), stored.pages.keys)
        }

    @Test
    fun answersNotWrittenYetAreForgottenAtSignOut() =
        runTest {
            val stored = MemoryNotPlacePages()
            val places = PinakesWebPagePlaces(rule = { true }, data = { CardData() }, now = { 0L }, remembered = stored)
            places.isPlace(ARTICLE)

            places.forget()
            places.save()

            assertEquals(emptyMap(), stored.pages)
            assertEquals(emptyList(), stored.writes)
        }

    @Test
    fun aPageAnsweredNoPlaceBeforeStaysLeftOutWhileItIsAskedAgainAndComesBackAsAPlace() =
        runTest {
            val again =
                mapOf(
                    ARTICLE to PageAnswer.NotPlaceToAskAgain,
                    MUSEUM to PageAnswer.NotPlaceToAskAgain,
                    UNANSWERED to PageAnswer.NotPlaceToAskAgain,
                )
            val places = FakeWebPagePlaces(before = again)
            val account = tagged(account(ARTICLE, MUSEUM, UNANSWERED, "geo:1,2"), MUSEUM)

            val known = withKnownPlaces(account, places)

            assertEquals(listOf("geo:1,2"), known.account.bookmarks.map { it.place }, "left out before any answer")
            assertEquals(emptyList(), known.account.tags)
            assertEquals(listOf(ARTICLE, MUSEUM, UNANSWERED), known.unchecked)
            val answered = notPlaces(known.unchecked, places, known.askedAgain)
            assertEquals(setOf(ARTICLE, UNANSWERED), answered, "no server answering keeps the earlier answer")
            assertEquals(1, places.saved, "the answers are saved once the checks end")
            val kept = known.answered(known.account, answered)
            assertEquals(listOf("geo:1,2", MUSEUM), kept.bookmarks.map { it.place }, "a place now")
            assertEquals(listOf(MUSEUM), kept.tags.map { it.place })
        }

    @Test
    fun aPageThatIsAPlaceNowIsNotAddedTwiceNorOverAWriteSinceTheRefresh() =
        runTest {
            val places = FakeWebPagePlaces(before = mapOf(MUSEUM to PageAnswer.NotPlaceToAskAgain))
            val known = withKnownPlaces(account(MUSEUM, "geo:1,2"), places)
            val written = CachedBookmark("/priv/social/v1/bookmarks/w", "geo:3,4")
            val now = known.account.copy(bookmarks = known.account.bookmarks + written + account(MUSEUM).bookmarks)

            val kept = known.answered(now, notPlaces(known.unchecked, places, known.askedAgain))

            assertEquals(listOf("geo:1,2", "geo:3,4", MUSEUM), kept.bookmarks.map { it.place })
        }

    @Test
    fun forgettingDropsEveryAnswerAlsoOnThePhoneAndTheAnswerOfAReadRunningThen() =
        runTest {
            val stored = MemoryNotPlacePages(mutableMapOf(MUSEUM to 0L))
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L }, remembered = stored)
            val running = async { places.isPlace(ARTICLE) }
            runCurrent()

            places.forget()

            assertEquals(false, running.await(), "the caller still gets its answer")
            assertNull(places.known(ARTICLE))
            assertNull(places.known(MUSEUM))
            assertEquals(emptyMap(), stored.pages)
        }

    @Test
    fun afterTheServerListChangedEveryPageIsAskedAgainNotAPlaceOnesHiddenMeanwhile() =
        runTest {
            // Answered no place a minute ago, before this start.
            val stored = MemoryNotPlacePages(mutableMapOf(NEWS to 0L))
            val data = CardData(answerTime = 1.seconds)
            var clock = 60_000L
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { clock }, remembered = stored)
            places.isPlace(MUSEUM)
            places.isPlace(ARTICLE)
            val running = async { places.isPlace(UNANSWERED) }
            runCurrent()

            places.askAgain()

            assertNull(places.known(MUSEUM), "a place answer is asked again, shown meanwhile")
            assertEquals(PageAnswer.NotPlaceToAskAgain, places.known(ARTICLE))
            assertEquals(PageAnswer.NotPlaceToAskAgain, places.known(NEWS), "also one kept on the phone")
            assertEquals(false, running.await(), "the caller still gets its answer")
            assertNull(places.known(UNANSWERED), "a read started before keeps no answer")
            clock = 0L
            assertEquals(PageAnswer.NotPlaceToAskAgain, places.known(ARTICLE), "also with the clock set back since")
            clock = 120_000L
            assertEquals(false, places.isPlace(ARTICLE))
            assertEquals(listOf(MUSEUM, ARTICLE, UNANSWERED, ARTICLE), data.asked)
            assertEquals(PageAnswer.NotPlace, places.known(ARTICLE), "the new list's answer is kept")
        }

    @Test
    fun aServerListChangedBeforeAnyQuestionAsksThePhonesAnswersAgainToo() =
        runTest {
            // Answered no place a minute before the list changed, in the run before this one.
            val stored = MemoryNotPlacePages(mutableMapOf(NEWS to 0L))
            val places = PinakesWebPagePlaces(rule = { true }, data = { CardData() }, now = { 60_000L }, remembered = stored)

            places.askAgain()

            assertEquals(PageAnswer.NotPlaceToAskAgain, places.known(NEWS))
        }

    @Test
    fun aRememberedAnswerTimedAfterNowIsAskedAgain() =
        runTest {
            // The clock was ahead when Pinakes answered, and was set back since.
            val stored = MemoryNotPlacePages(mutableMapOf(ARTICLE to 10 * 60 * 60 * 1000L))
            val places = PinakesWebPagePlaces(rule = { true }, data = { CardData() }, now = { 0L }, remembered = stored)

            assertEquals(PageAnswer.NotPlaceToAskAgain, places.known(ARTICLE))
        }

    @Test
    fun aCancelledReadOfTheRememberedAnswersIsDoneAgainByTheNextQuestion() =
        runTest {
            val stored = MemoryNotPlacePages(mutableMapOf(ARTICLE to 0L)).apply { failure = CancellationException("stopped") }
            val places = PinakesWebPagePlaces(rule = { true }, data = { CardData() }, now = { 0L }, remembered = stored)
            assertFailsWith<CancellationException> { places.known(ARTICLE) }
            stored.failure = null

            assertEquals(PageAnswer.NotPlace, places.known(ARTICLE))
        }

    @Test
    fun theNewestHalfOfTheKeptAnswersIsReadBackSoNewOnesFindRoom() =
        runTest {
            val pages = (1..6).map { "https://news.example.org/$it" }
            val stored = MemoryNotPlacePages(pages.withIndex().associate { (i, page) -> page to i.toLong() }.toMutableMap())
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 10L }, remembered = stored, kept = 4)

            assertEquals(listOf(null, null, null, null, PageAnswer.NotPlace, PageAnswer.NotPlace), pages.map { places.known(it) })
            places.isPlace(MUSEUM)
            places.isPlace(ARTICLE)
            assertEquals(PageAnswer.Place, places.known(MUSEUM))
            assertEquals(PageAnswer.NotPlace, places.known(ARTICLE))
        }

    @Test
    fun aCardIsAPlaceByItsTypeOrItsPoint() {
        assertTrue(parsePinakesCard(PlaceFixtures.read("pinakes-card-kunsthaus.json")).isPlace)
        val article = parsePinakesCard("""{"id":"a","uri":"$ARTICLE","type":"Article","type_path":["Thing","CreativeWork","Article"]}""")
        assertFalse(article.isPlace)
        assertEquals(listOf("Thing", "CreativeWork", "Article"), article.typePath)
        assertTrue(parsePinakesCard("""{"id":"p","uri":"$MUSEUM","type":"Place"}""").isPlace, "a Place without a type path")
        assertTrue(
            parsePinakesCard(
                """{"id":"m","uri":"$MUSEUM","type":"Museum","type_path":["Thing","Place","CivicStructure","Museum"]}""",
            ).isPlace,
            "a kind of Place without a point",
        )
        assertTrue(parsePinakesCard("""{"id":"e","uri":"$MUSEUM","type":"Event","point":{"lat":47.37,"lon":8.54}}""").isPlace, "on the map")
    }

    @Test
    fun pinakesAnswersArePlaceNotAPlaceOrUnansweredAndAnswersAreKept() =
        runTest {
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0 })

            assertEquals(true, places.isPlace(MUSEUM))
            assertEquals(false, places.isPlace(ARTICLE), "a card that is not a place")
            assertEquals(false, places.isPlace("https://unknown.example.org/"), "a page Pinakes does not know")
            data.down = true
            assertNull(places.isPlace(UNANSWERED))
            assertNull(places.known(UNANSWERED), "no answer is not kept")
            assertEquals(true, places.isPlace(MUSEUM), "kept from the first answer")
            assertEquals(false, places.isPlace(ARTICLE))
            data.down = false
            assertEquals(false, places.isPlace(UNANSWERED), "asked again once a server answers")
            assertEquals(listOf(MUSEUM, ARTICLE, "https://unknown.example.org/", UNANSWERED, UNANSWERED), data.asked)
        }

    @Test
    fun atMostTheKeptNumberOfAnswersIsKept() =
        runTest {
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0 }, kept = 1)

            places.isPlace(MUSEUM)
            places.isPlace(ARTICLE)
            places.isPlace(MUSEUM)
            places.isPlace(ARTICLE)

            assertEquals(listOf(MUSEUM, ARTICLE, ARTICLE), data.asked)
        }

    @Test
    fun atMostThreeCardsAreReadAtATimeWhenTheAccountAndTheCollectionsCheckTogether() =
        runTest {
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0 })
            val bookmarked = List(6) { "https://example.org/b$it" }
            val collected = List(6) { "https://example.org/c$it" }

            listOf(bookmarked, collected).map { async { notPlaces(it, places) } }.awaitAll()

            assertEquals(3, data.mostReading)
            assertEquals(12, data.asked.size)
            assertEquals(4000, currentTime, "12 reads, 3 at a time")
        }

    @Test
    fun aPageBookmarkedAndInACollectionIsReadOnceWhenBothCheckIt() =
        runTest {
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0 })

            val (account, collections) =
                listOf(listOf(ARTICLE, MUSEUM), listOf(MUSEUM, ARTICLE)).map { async { notPlaces(it, places) } }.awaitAll()

            assertEquals(setOf(ARTICLE), account)
            assertEquals(setOf(ARTICLE), collections)
            assertEquals(listOf(ARTICLE, MUSEUM), data.asked)
            assertEquals(1000, currentTime)
        }

    @Test
    fun noServerAnsweringIsHandedToThoseWaitingAndAskedAgainLater() =
        runTest {
            val data = CardData(answerTime = 1.seconds)
            data.down = true
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0 })

            assertEquals(listOf(null, null), List(2) { async { places.isPlace(ARTICLE) } }.awaitAll())
            assertEquals(listOf(ARTICLE), data.asked)
            data.down = false
            assertEquals(false, places.isPlace(ARTICLE))
            assertEquals(listOf(ARTICLE, ARTICLE), data.asked)
        }

    @Test
    fun whenTheReadAPageWaitsForIsCancelledTheOneWaitingReadsIt() =
        runTest {
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0 })

            val cancelled = async { withTimeoutOrNull(500) { places.isPlace(ARTICLE) } }
            val waiting =
                async {
                    delay(100)
                    places.isPlace(ARTICLE)
                }

            assertNull(cancelled.await(), "out of its budget")
            assertEquals(false, waiting.await())
            assertEquals(listOf(ARTICLE, ARTICLE), data.asked)
            assertEquals(1500, currentTime, "read again when the first read was cancelled")
        }

    @Test
    fun aCallerCancelledWhileItWaitsLeavesTheReadToTheOneThatAsked() =
        runTest {
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0 })

            val asking = async { places.isPlace(ARTICLE) }
            val waiting = launch { places.isPlace(ARTICLE) }
            runCurrent()
            waiting.cancel()

            assertEquals(false, asking.await())
            assertTrue(waiting.isCancelled)
            assertEquals(listOf(ARTICLE), data.asked)
        }

    @Test
    fun aReadThatFailsFailsThoseWaitingAndTheNextCallReadsAgain() =
        runTest {
            val data = CardData(answerTime = 1.seconds)
            data.broken = true
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0 })

            val calls = List(2) { async { runCatching { places.isPlace(ARTICLE) } } }.awaitAll()

            calls.forEach { assertFailsWith<IllegalStateException> { it.getOrThrow() } }
            assertEquals(listOf(ARTICLE), data.asked)
            data.broken = false
            assertEquals(false, places.isPlace(ARTICLE))
            assertEquals(listOf(ARTICLE, ARTICLE), data.asked)
        }

    // --- The names round's cards ([PinakesWebPagePlaces.card]) ---------------------------------

    @Test
    fun theNamesRoundGetsTheCardsTheChecksReadWithoutAskingAgain() =
        runTest {
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L })
            assertEquals(true, places.isPlace(MUSEUM))
            assertEquals(false, places.isPlace(ARTICLE))

            val reads = readNames(listOf(MUSEUM, ARTICLE), places)

            assertEquals(listOf(MUSEUM, ARTICLE), data.asked, "each page read once, for its check and its name")
            assertEquals("Kunsthaus", reads.names.getValue(MUSEUM).name)
            assertEquals(CardName(null, null), reads.names.getValue(ARTICLE), "no place names nothing")
            assertFalse(reads.down)
        }

    @Test
    fun theNamesRoundLooksUpTheLinksThatAreNoWebPageTogether() =
        runTest {
            val data = CardData()
            val kunsthaus = "https://www.openstreetmap.org/relation/3768127"
            // Another spelling of Schober's link, one of its card's refs.
            val schober = "http://www.openstreetmap.org/node/270803095"
            val unknown = "https://www.openstreetmap.org/node/2"
            val noScheme = "www.openstreetmap.org/node/3"
            val places = PinakesWebPagePlaces(rule = { it.startsWith("https://www.kunsthaus.ch") }, data = { data }, now = { 0L })

            val reads = readNames(listOf(MUSEUM, kunsthaus, schober, unknown, noScheme), places)

            // One lookup for the links Pinakes takes together; the web page is read with its check.
            assertEquals(listOf(listOf(kunsthaus, schober, unknown)), data.lookedUp)
            assertEquals("Kunsthaus", reads.names.getValue(kunsthaus).name)
            assertEquals("Conditorei schober", reads.names.getValue(schober).name)
            // What the lookup did not settle is read on its own, as before.
            assertEquals(setOf(MUSEUM, unknown, noScheme), data.asked.toSet())
            assertEquals("Kunsthaus", reads.names.getValue(MUSEUM).name)
            assertEquals(CardName(null, null), reads.names.getValue(unknown))
            assertFalse(reads.down)
        }

    @Test
    fun whenTheLookupFindsNoServerEachPlaceIsReadOnItsOwn() =
        runTest {
            val data = CardData()
            val kunsthaus = "https://www.openstreetmap.org/relation/3768127"
            val lookupDown =
                object : PlaceData by data {
                    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> = SourceAnswer.Unreachable
                }
            val places = PinakesWebPagePlaces(rule = { false }, data = { lookupDown }, now = { 0L })

            val reads = readNames(listOf(kunsthaus), places)

            assertEquals(listOf(kunsthaus), data.asked)
            assertEquals(CardName(null, null), reads.names.getValue(kunsthaus))
            assertFalse(reads.down)
        }

    @Test
    fun aCardIsHandedOverOnceAndOnlyWithinTheHourOfItsRead() =
        runTest {
            val data = CardData()
            var clock = 0L
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { clock })
            places.isPlace(MUSEUM)
            places.isPlace(ARTICLE)

            places.card(MUSEUM)
            places.card(MUSEUM)
            clock = 60 * 60 * 1000L
            places.card(ARTICLE)

            assertEquals(listOf(MUSEUM, ARTICLE, MUSEUM, ARTICLE), data.asked)
        }

    @Test
    fun aCardTheNamesRoundReadAnswersTheCheck() =
        runTest {
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L })

            places.card(ARTICLE)

            assertEquals(PageAnswer.NotPlace, places.known(ARTICLE))
            assertEquals(false, places.isPlace(ARTICLE))
            assertEquals(listOf(ARTICLE), data.asked)
        }

    @Test
    fun aCheckAndTheNamesRoundAskingAtOnceShareOneRead() =
        runTest {
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L })

            val check = async { places.isPlace(MUSEUM) }
            val name = async { places.card(MUSEUM) }
            val nameFirst = async { places.card(ARTICLE) }
            runCurrent()
            val checkAfter = async { places.isPlace(ARTICLE) }

            assertEquals(true, check.await())
            assertEquals("Kunsthaus", (name.await() as SourceAnswer.Answered).value?.name)
            assertEquals(false, checkAfter.await())
            assertTrue(nameFirst.await() is SourceAnswer.Answered)
            assertEquals(listOf(MUSEUM, ARTICLE), data.asked)
            places.card(MUSEUM)
            assertEquals(listOf(MUSEUM, ARTICLE, MUSEUM), data.asked, "the shared read's card was taken")
        }

    @Test
    fun noCardIsHandedOverAfterTheServerListChangedOrSignOut() =
        runTest {
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L })
            places.isPlace(MUSEUM)
            places.isPlace(ARTICLE)

            places.askAgain()
            places.card(MUSEUM)
            places.forget()
            places.card(MUSEUM)
            places.isPlace(ARTICLE)
            places.forget()
            places.card(ARTICLE)

            assertEquals(listOf(MUSEUM, ARTICLE, MUSEUM, MUSEUM, ARTICLE, ARTICLE), data.asked)
        }

    @Test
    fun aLinkThatIsNoWebPageIsReadAsItIs() =
        runTest {
            val data = CardData()
            val osm = "https://www.openstreetmap.org/node/1"
            val places = PinakesWebPagePlaces(rule = { it != osm }, data = { data }, now = { 0L })

            places.card(osm)
            places.card(osm)

            assertEquals(listOf(osm, osm), data.asked)
            assertNull(places.known(osm), "no check's answer")
        }

    @Test
    fun aCheckReadStillRunningWhenTheServerListChangesLeavesNoCard() =
        runTest {
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L })
            val running = async { places.isPlace(MUSEUM) }
            runCurrent()

            places.askAgain()
            running.await()
            places.card(MUSEUM)

            assertEquals(listOf(MUSEUM, MUSEUM), data.asked)
        }

    @Test
    fun theNewest200CardsOfChecksAreHandedOverAndANamesReadPushesNoneOut() =
        runTest {
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L })
            val pages = List(201) { "https://page.example.org/$it" }
            pages.forEach { places.isPlace(it) }

            places.card(MUSEUM)
            pages.drop(1).forEach { places.card(it) }
            places.card(pages.first())

            assertEquals(pages + MUSEUM + pages.first(), data.asked, "the oldest was pushed out by the 201st check")
        }

    @Test
    fun aNamesReadOfAPageKeptAsNoPlaceOnThePhoneThatIsAPlaceNowForgetsItThere() =
        runTest {
            val stored = MemoryNotPlacePages(mutableMapOf(MUSEUM to 0L))
            val data = CardData()
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 60_000L }, remembered = stored)

            places.card(MUSEUM)
            places.save()

            assertEquals(emptyMap(), stored.pages)
            assertEquals(PageAnswer.Place, places.known(MUSEUM))
        }

    @Test
    fun theNamesRoundsReadsOfWebPagesCountTowardTheChecksThreeAtATime() =
        runTest {
            val data = CardData(answerTime = 1.seconds)
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L })

            val checks = listOf(MUSEUM, ARTICLE, NEWS).map { async { places.isPlace(it) } }
            val name = async { places.card(UNANSWERED) }
            checks.awaitAll()
            name.await()

            assertEquals(3, data.mostReading)
            assertEquals(listOf(MUSEUM, ARTICLE, NEWS, UNANSWERED), data.asked)
        }

    @Test
    fun aNamesRoundWithPinakesDownGetsNoCardAndKeepsNoAnswer() =
        runTest {
            val data = CardData()
            data.down = true
            val places = PinakesWebPagePlaces(rule = { true }, data = { data }, now = { 0L })

            assertEquals(SourceAnswer.Unreachable, places.card(MUSEUM))
            data.down = false
            assertNull(places.known(MUSEUM))
            assertEquals(true, places.isPlace(MUSEUM))
            assertEquals(listOf(MUSEUM, MUSEUM), data.asked)
        }
}

/**
 * Pinakes with the Kunsthaus' card under [MUSEUM] and an article's under [ARTICLE]; nothing else is
 * asked. Each card read takes [answerTime].
 */
internal class CardData(
    private val answerTime: Duration = Duration.ZERO,
) : PlaceData {
    var down = false

    /** Each read throws. */
    var broken = false
    val asked = mutableListOf<String>()
    private var reading = 0

    /** The most card reads that ran at once. */
    var mostReading = 0

    /** The links of each lookup, which answers with the cards of Zürich's lookup fixture. */
    val lookedUp = mutableListOf<List<String>>()

    override suspend fun cards(uris: List<String>): SourceAnswer<List<PlaceCardInfo>> {
        lookedUp += uris
        if (down) return SourceAnswer.Unreachable
        return SourceAnswer.Answered(parsePinakesCards(PlaceFixtures.read("pinakes-lookup-zurich.json")), "p")
    }

    override suspend fun resolve(uri: String): SourceAnswer<PlaceCardInfo?> = error("names are read, never resolved")

    override suspend fun card(uris: List<String>): SourceAnswer<PlaceCardInfo?> {
        asked += uris
        mostReading = maxOf(mostReading, ++reading)
        try {
            delay(answerTime)
        } finally {
            reading--
        }
        check(!broken) { "broken" }
        if (down) return SourceAnswer.Unreachable
        val card =
            when (uris.single()) {
                MUSEUM -> {
                    parsePinakesCard(PlaceFixtures.read("pinakes-card-kunsthaus.json"))
                }

                ARTICLE -> {
                    parsePinakesCard(
                        """{"id":"a","uri":"$ARTICLE","type":"Article","type_path":["Thing","CreativeWork","Article"]}""",
                    )
                }

                else -> {
                    null
                }
            }
        return SourceAnswer.Answered(card, "p")
    }

    override suspend fun collections(
        cardId: String,
        viewer: String?,
    ): SourceAnswer<CollectionRefs> = error("not asked")

    override suspend fun placesIn(
        bbox: GeoBox,
        cursor: String?,
    ): SourceAnswer<MapPlacesPage> = error("not asked")

    override suspend fun views(
        uris: List<String>,
        viewer: String?,
    ): SourceAnswer<List<ResourceView>> = error("not asked")

    override suspend fun posts(
        resourceId: String,
        embeds: Boolean,
        skip: Int,
        limit: Int,
    ): SourceAnswer<List<PlacePost>> = error("not asked")

    override suspend fun people(
        ids: List<String>,
        viewer: String?,
    ): SourceAnswer<List<PlacePerson>> = error("not asked")

    override suspend fun lists(
        postUris: List<String>,
        viewer: String?,
    ): SourceAnswer<List<PlaceList>> = error("not asked")
}
