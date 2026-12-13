package to.pubky.maps.account

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import to.pubky.maps.cache.CachedAccount
import to.pubky.maps.cache.NotPlacePages
import to.pubky.maps.place.LOOKUP_BATCH
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceData
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.write.PlaceCards
import to.pubky.maps.write.lookupTakes
import to.pubky.maps.write.settledCards
import kotlin.coroutines.CoroutineContext
import kotlin.coroutines.EmptyCoroutineContext
import kotlin.time.Duration.Companion.seconds

/** What the answers a [WebPagePlaces] holds say about a web page. */
enum class PageAnswer {
    /** Its card is a place. */
    Place,

    /** Pinakes answered it is no place, recently enough not to ask again. */
    NotPlace,

    /**
     * Pinakes answered it is no place long enough ago to ask again: it stays hidden while it is asked,
     * so a bookmark or collection item does not show and go again under the user's finger.
     */
    NotPlaceToAskAgain,
}

/**
 * Which of the web pages the user bookmarked, tagged or put in a collection are places. The
 * bookmarks, tags and collections folders are shared with other apps: a web page is a place only
 * when Pinakes has a place card for it (the app keeps a card without an OpenStreetMap element under
 * the card's URI, e.g. a museum's site), while an article another app bookmarked, tagged or collected
 * is not one. The account refresh and the collections' reads ask the same instance.
 */
interface WebPagePlaces {
    /** Whether [target] is a web page that needs a place card to be a place (the core's `needsPlaceCard`); map links do not. */
    fun needsCard(target: String): Boolean

    /** What the answers [isPlace] gave say about [uri], without asking; null when there is none. */
    suspend fun known(uri: String): PageAnswer?

    /**
     * Forgets every answer, also those kept on the phone, and the answers of the reads running now
     * (they still answer their callers): at sign-out, as the pages name what the user bookmarked.
     */
    suspend fun forget()

    /**
     * Asks every page again, as the user changed the Pinakes server list: a place answer is dropped
     * (the page shows while it is asked), a not-a-place one is to ask again ([PageAnswer.NotPlaceToAskAgain]:
     * hidden while it is asked), and the reads running now keep no answer (they came from the earlier
     * list). Those kept on the phone stay until a new answer replaces them; read back after a restart,
     * one answered within the hour before it is not asked again for the rest of that hour.
     */
    suspend fun askAgain()

    /**
     * Whether the web page [uri] is a place: true when Pinakes' card for it is a place, false when
     * Pinakes does not know the page or knows it as something else, null when no Pinakes server
     * answered. Call [save] after a round of questions.
     */
    suspend fun isPlace(uri: String): Boolean?

    /**
     * Writes to the phone, in one go, the changes to the kept not-a-place answers that the answers of
     * [isPlace] since the last save make: a page answered no place is added (or its time renewed), and
     * a page answered no place before whose card is a place now is removed. Until then those changes
     * are in memory only: [forget] drops them, and when the process dies they are lost and their pages
     * asked again after the next start (one whose card became a place stays hidden while it is asked).
     */
    suspend fun save()
}

/**
 * [WebPagePlaces] by the card reads of [data] (Pinakes through the user's server list). A place
 * answer is kept while the process lives; a not-a-place answer is asked again once it is
 * [notPlaceKept] ms old ([now] in epoch ms), so a 404 from a later server of the list while the first
 * was down, or a card retyped since, hides a bookmark, tag or collection item only until a refresh
 * after that. At most [kept] answers are kept.
 *
 * The not-a-place answers are also kept in [remembered] (read on the first question, written by
 * [save] through [io]), for [REMEMBERED_MS]: after a restart a page answered no place is not
 * shown again for the seconds until its answer, and one answered within the hour is not asked again.
 * At most half of [kept] are read back, the newest, so new answers still find room. A disk that fails
 * leaves the answers in memory only. An answer timed after [now] (the clock was set back since) is
 * asked again. The answers of a round of checks are written together and outside [lock]: a write per
 * answer under it would hold the other reads for the disk, about 4 ms each on a desktop disk, 0.4 s for
 * the 100 pages of a refresh.
 *
 * At most [PARALLEL_CHECKS] card reads run at a time, whoever asks: the account refresh and a collections
 * read both check pages at sign-in, and they share Pinakes with the place pages and the map's Pubky
 * places, so a burst could make a server refuse them. A page asked about while its read runs waits
 * for that read's answer instead of reading the card again (a page both bookmarked and in a
 * collection); when that read is cancelled (its refresh's budget ran out or a new refresh started),
 * the next one waiting reads it.
 *
 * It also gives the names round its cards ([PlaceCards], the cards of places the user's data holds
 * without a name or point), so a web page is read once for both at sign-in: a web page's card is
 * read as a check's is (an answer kept for the checks too, a running read shared), and a card a check
 * read is handed over once without asking again, within [notPlaceKept] of its read ([CARDS_HANDED]
 * at most, the newest). The links that are no web page (OpenStreetMap or `pubky://` links) are looked
 * up together ([cards]); one the lookup does not settle is read as it is.
 */
class PinakesWebPagePlaces(
    private val rule: (String) -> Boolean,
    private val data: () -> PlaceData,
    private val now: () -> Long,
    private val remembered: NotPlacePages? = null,
    private val io: CoroutineContext = EmptyCoroutineContext,
    private val kept: Int = KEPT,
    private val notPlaceKept: Long = NOT_PLACE_KEPT_MS,
) : WebPagePlaces,
    PlaceCards {
    private val lock = Mutex()
    private val permits = Semaphore(PARALLEL_CHECKS)

    /** Held while [remembered] is written, so writes keep their order and [forget]'s comes last. */
    private val writing = Mutex()

    /**
     * By page: the answer [save] writes next, when it was answered no place, or null when its card
     * is a place now (after a not-a-place answer).
     */
    private val unsaved = LinkedHashMap<String, Long?>()

    /** By page: the answer of its card read that runs now. */
    private val reading = HashMap<String, CompletableDeferred<SourceAnswer<PlaceCardInfo?>>>()

    /** By page: the card a read answered, and when, until [card] takes it; oldest first. */
    private val cardsRead = LinkedHashMap<String, Pair<SourceAnswer.Answered<PlaceCardInfo?>, Long>>()

    /** By page: whether it is a place, and when a server said so. */
    private val answers = HashMap<String, Pair<Boolean, Long>>()

    /** Whether [remembered] was read into [answers] (or failed to be). */
    private var rememberedRead = false

    /** Raised by [forget] and [askAgain]: a read started before it keeps no answer. */
    private var generation = 0

    override fun needsCard(target: String): Boolean = rule(target)

    override suspend fun known(uri: String): PageAnswer? = lock.withLock { keptAnswer(uri) }

    /** The kept answer for [uri]; under [lock]. */
    private suspend fun keptAnswer(uri: String): PageAnswer? {
        readRemembered()
        val (place, answeredAt) = answers[uri] ?: return null
        return when {
            place -> PageAnswer.Place
            now() - answeredAt in 0 until notPlaceKept -> PageAnswer.NotPlace
            else -> PageAnswer.NotPlaceToAskAgain
        }
    }

    /** Reads the remembered answers once (again after a cancelled read); under [lock]. */
    private suspend fun readRemembered() {
        if (rememberedRead) return
        val store = remembered
        if (store == null) {
            rememberedRead = true
            return
        }
        val stored =
            try {
                withContext(io) { store.read(since = now() - REMEMBERED_MS) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                emptyMap()
            }
        rememberedRead = true
        stored.entries
            .sortedByDescending { it.value }
            .take(kept / 2)
            .forEach { (uri, answeredAt) -> if (uri !in answers) answers[uri] = false to answeredAt }
    }

    override suspend fun forget() {
        withContext(NonCancellable) {
            writing.withLock {
                lock.withLock {
                    generation++
                    answers.clear()
                    unsaved.clear()
                    cardsRead.clear()
                    rememberedRead = true
                }
                remembered?.let { store -> runCatching { withContext(io) { store.clear() } } }
            }
        }
    }

    override suspend fun askAgain() {
        withContext(NonCancellable) {
            lock.withLock {
                readRemembered()
                generation++
                cardsRead.clear()
                answers.entries.removeAll { (_, answer) -> answer.first }
                answers.entries.forEach { it.setValue(false to LONG_AGO) }
            }
        }
    }

    override suspend fun save() {
        val store = remembered ?: return
        withContext(NonCancellable) {
            writing.withLock {
                val batch = lock.withLock { unsaved.toMap().also { unsaved.clear() } }
                if (batch.isEmpty()) return@withLock
                val notPlaces = HashMap<String, Long>()
                val places = HashSet<String>()
                batch.forEach { (uri, answeredAt) -> if (answeredAt == null) places += uri else notPlaces[uri] = answeredAt }
                runCatching { withContext(io) { store.write(notPlaces, places) } }
            }
        }
    }

    /** Keeps the answer [place] for [uri] for [save] to write; under [lock]. */
    private fun remember(
        uri: String,
        place: Boolean,
        answeredAt: Long,
        wasNotPlace: Boolean,
    ) {
        if (remembered == null || (place && !wasNotPlace)) return
        unsaved[uri] = if (place) null else answeredAt
    }

    override suspend fun isPlace(uri: String): Boolean? =
        when (val read = cardOf(uri, kept = true)) {
            is CardRead.Kept -> read.place
            is CardRead.Card -> read.answer.isPlace()
        }

    /**
     * The card of [place] for the names round: a web page's as [isPlace] reads it, a card a check read
     * handed over once ([cardsRead]); any other link's straight from Pinakes.
     */
    override suspend fun card(place: String): SourceAnswer<PlaceCardInfo?> {
        if (!withContext(io) { rule(place) }) return withContext(io) { data() }.card(listOf(place))
        lock.withLock {
            val (card, readAt) = cardsRead.remove(place) ?: return@withLock
            if (now() - readAt in 0 until notPlaceKept) return card
        }
        val read = cardOf(place, kept = false) as CardRead.Card
        // A check's read it waited on left its card to hand over.
        lock.withLock { cardsRead.remove(place) }
        return read.answer
    }

    /**
     * The cards of [places] that are no web page, in one Pinakes lookup ([PlaceData.cards]) of those it
     * takes ([lookupTakes]); a web page is read as [card] reads it, with its check.
     */
    override suspend fun cards(places: List<String>): SourceAnswer<Map<String, PlaceCardInfo>>? {
        val links =
            withContext(io) { places.filterNot(rule) }
                .filter(::lookupTakes)
                .distinct()
                .take(LOOKUP_BATCH)
        if (links.isEmpty()) return null
        return when (val answer = withContext(io) { data() }.cards(links)) {
            is SourceAnswer.Answered -> SourceAnswer.Answered(settledCards(links, answer.value), answer.server)
            SourceAnswer.Unreachable -> SourceAnswer.Unreachable
        }
    }

    /** What [cardOf] found: the answer kept for the page, or its card. */
    private sealed interface CardRead {
        data class Kept(
            val place: Boolean,
        ) : CardRead

        data class Card(
            val answer: SourceAnswer<PlaceCardInfo?>,
        ) : CardRead
    }

    /**
     * The card of [uri], from the read that runs for it or a new one; with [kept], the answer kept for
     * it instead when there is one that is not to ask again.
     */
    private suspend fun cardOf(
        uri: String,
        kept: Boolean,
    ): CardRead {
        while (true) {
            var own = false
            // One look under the lock, so a read that ends meanwhile is not started again.
            val answer =
                lock.withLock {
                    // Also for the names round: its answer may replace a not-a-place one kept on the phone.
                    readRemembered()
                    if (kept) {
                        when (keptAnswer(uri)) {
                            PageAnswer.Place -> {
                                return CardRead.Kept(true)
                            }

                            PageAnswer.NotPlace -> {
                                return CardRead.Kept(false)
                            }

                            PageAnswer.NotPlaceToAskAgain, null -> {}
                        }
                    }
                    reading.getOrPut(uri) { CompletableDeferred<SourceAnswer<PlaceCardInfo?>>().also { own = true } } to generation
                }
            if (own) return CardRead.Card(read(uri, answer.first, answer.second, handOver = kept))
            try {
                return CardRead.Card(answer.first.await())
            } catch (e: CancellationException) {
                // This caller was cancelled itself, or the read it waited for was: then it reads.
                currentCoroutineContext().ensureActive()
            }
        }
    }

    /**
     * Reads the card of [uri] and hands its answer, or its failure (also its cancellation), to those
     * waiting on [answer]; the answer, and with [handOver] the card for [card] to take, are kept only
     * when no [forget] or [askAgain] came since [startedIn]. The bookkeeping cannot be cancelled, so no
     * one waits on a read that ended.
     */
    private suspend fun read(
        uri: String,
        answer: CompletableDeferred<SourceAnswer<PlaceCardInfo?>>,
        startedIn: Int,
        handOver: Boolean,
    ): SourceAnswer<PlaceCardInfo?> {
        val read = runCatching { permits.withPermit { withContext(io) { data() }.card(listOf(uri)) } }
        val card = read.getOrNull()
        withContext(NonCancellable) {
            lock.withLock {
                try {
                    if (card is SourceAnswer.Answered && startedIn == generation) {
                        val answeredAt = now()
                        if (answers.size < kept || uri in answers) {
                            val place = card.isPlace() == true
                            val wasNotPlace = answers.put(uri, place to answeredAt)?.first == false
                            remember(uri, place, answeredAt, wasNotPlace)
                        }
                        // A check's card, for the names round; a names read's own card it has.
                        if (handOver) {
                            cardsRead.remove(uri)
                            cardsRead[uri] = card to answeredAt
                            if (cardsRead.size > CARDS_HANDED) cardsRead.remove(cardsRead.keys.first())
                        }
                    }
                } finally {
                    reading.remove(uri)
                    read.fold(answer::complete, answer::completeExceptionally)
                }
            }
        }
        return read.getOrThrow()
    }

    private companion object {
        const val KEPT = 2000

        /**
         * Cards a check read that [card] can take: the pages two rounds of checks ask (a refresh's and a
         * collections read's), as the names round asks them after the checks, a few at a time.
         */
        const val CARDS_HANDED = 2 * MAX_PAGE_CHECKS
        const val NOT_PLACE_KEPT_MS = 60 * 60 * 1000L

        /**
         * When [askAgain] says its not-a-place answers were given: older than any [notPlaceKept], whatever
         * the clock says later (half of Long's range, so `now() - LONG_AGO` cannot overflow).
         */
        const val LONG_AGO = Long.MIN_VALUE / 2

        /**
         * How long a not-a-place answer is remembered on the phone: each refresh that asks a page
         * again writes its new answer, so only pages no longer bookmarked, tagged or collected age out.
         */
        const val REMEMBERED_MS = 30 * 24 * 60 * 60 * 1000L
    }
}

/** Whether a card read answered that the page is a place: null when no server answered. */
private fun SourceAnswer<PlaceCardInfo?>.isPlace(): Boolean? =
    when (this) {
        is SourceAnswer.Answered -> value?.isPlace == true
        SourceAnswer.Unreachable -> null
    }

/**
 * At most this many bookmarked or tagged web pages are asked about in one account refresh, and at
 * most this many web pages in collections in one read of the collections ([to.pubky.maps.write.knownListPages]);
 * the others are kept until a later one asks about them. Pages with a kept answer
 * ([WebPagePlaces.known]) are not asked and do not count, so each refresh or read reaches pages the
 * ones before did not.
 */
internal const val MAX_PAGE_CHECKS = 100

/**
 * Web pages are checked this many at a time, by each caller of [notPlaces] (so it stops soon once no
 * server answers) and by [PinakesWebPagePlaces] for all of them together. With every server down,
 * each caller's pages already waiting for one of the shared reads are still asked about, so the
 * account refresh and a collections read at once make up to twice this many reads, in two rounds.
 */
private const val PARALLEL_CHECKS = 3

/**
 * The longest the checks of one refresh take; the pages not answered by then are kept. The user's
 * data from the homeserver is shown before them, so they never hold it back.
 */
internal val CHECKS_BUDGET = 10.seconds

/** [account] after the answers [places] already holds, and the web pages to ask about. */
internal class KnownPlaces(
    /** The account before the answers, as the homeserver gave it. */
    val loaded: CachedAccount,
    val account: CachedAccount,
    /**
     * At most [MAX_PAGE_CHECKS] web pages [places] holds no answer for, or a not-a-place one to ask
     * again: the bookmarked ones in bookmark order, then the tagged ones in tag order.
     */
    val unchecked: List<String>,
    /** The pages of [unchecked] that are left out of [account] while they are asked again. */
    val askedAgain: Set<String>,
)

/**
 * [account] without the bookmarks and tags of web pages whose kept answer says they are no place
 * (map links and pages without a kept answer stay), and the pages to ask about.
 */
internal suspend fun withKnownPlaces(
    account: CachedAccount,
    places: WebPagePlaces,
): KnownPlaces {
    val notPlaces = HashSet<String>()
    val unchecked = ArrayList<String>()
    val askedAgain = HashSet<String>()
    val pages =
        (account.bookmarks.map { it.place } + account.tags.map { it.place })
            .filter(places::needsCard)
            .distinct()
    for (page in pages) {
        val known = places.known(page)
        if (known == PageAnswer.NotPlace || known == PageAnswer.NotPlaceToAskAgain) notPlaces += page
        if ((known == null || known == PageAnswer.NotPlaceToAskAgain) && unchecked.size < MAX_PAGE_CHECKS) {
            unchecked += page
            if (known == PageAnswer.NotPlaceToAskAgain) askedAgain += page
        }
    }
    return KnownPlaces(account, account.withoutPagesOf(notPlaces), unchecked, askedAgain)
}

/**
 * Which of [pages] [places] says are no place. A page is not in the answer when its card is a place,
 * when no Pinakes server answered for it (a missing service never hides the user's data; once no
 * server answered, the pages not asked yet are not asked) and when no answer came within
 * [CHECKS_BUDGET], except a page of [hidden] (shown as no place by an earlier answer, asked again):
 * it is in the answer unless its card is a place now. The answers are saved ([WebPagePlaces.save])
 * once the checks end, also when they are cancelled.
 */
internal suspend fun notPlaces(
    pages: List<String>,
    places: WebPagePlaces,
    hidden: Set<String> = emptySet(),
): Set<String> {
    if (pages.isEmpty()) return hidden
    try {
        return askAbout(pages, places, hidden)
    } finally {
        places.save()
    }
}

/** [notPlaces] for [pages] that are not empty, without saving the answers. */
private suspend fun askAbout(
    pages: List<String>,
    places: WebPagePlaces,
    hidden: Set<String>,
): Set<String> {
    val permits = Semaphore(PARALLEL_CHECKS)
    val lock = Mutex()
    val notPlaces = HashSet<String>()
    val isPlace = HashSet<String>()
    var unreachable = false
    withTimeoutOrNull(CHECKS_BUDGET) {
        coroutineScope {
            pages
                .map { page ->
                    launch {
                        permits.withPermit {
                            if (lock.withLock { unreachable }) return@withPermit
                            val place = places.isPlace(page)
                            lock.withLock {
                                if (place == null) unreachable = true
                                if (place == false) notPlaces += page
                                if (place == true) isPlace += page
                            }
                        }
                    }
                }.joinAll()
        }
    }
    return lock.withLock { notPlaces + (hidden - isPlace) }
}

/**
 * [account] (the cached one now) after [notPlaces], the answer of [notPlaces] for [KnownPlaces.unchecked]:
 * without the bookmarks and tags of the pages answered no place, and, with [comeBack], with those of
 * the pages of [KnownPlaces.askedAgain] that are places now (without it they show from the next
 * refresh, whose answers then hold the place answer).
 */
internal fun KnownPlaces.answered(
    account: CachedAccount,
    notPlaces: Set<String>,
    comeBack: Boolean = true,
): CachedAccount {
    val dropped = account.withoutPagesOf(notPlaces - askedAgain)
    return if (comeBack) dropped.withPagesOf(askedAgain - notPlaces, loaded) else dropped
}

/** This account without the bookmarks and tags of [pages]; the same account when it has none of them. */
internal fun CachedAccount.withoutPagesOf(pages: Set<String>): CachedAccount =
    if (bookmarks.none { it.place in pages } && tags.none { it.place in pages }) {
        this
    } else {
        copy(bookmarks = bookmarks.filterNot { it.place in pages }, tags = tags.filterNot { it.place in pages })
    }

/**
 * This account with the bookmarks and tags of [pages] that [loaded] has and it lacks (by path) added
 * at the end; the same account when there are none.
 */
private fun CachedAccount.withPagesOf(
    pages: Set<String>,
    loaded: CachedAccount,
): CachedAccount {
    val bookmarkPaths = bookmarks.mapTo(HashSet()) { it.path }
    val tagPaths = tags.mapTo(HashSet()) { it.path }
    val newBookmarks = loaded.bookmarks.filter { it.place in pages && it.path !in bookmarkPaths }
    val newTags = loaded.tags.filter { it.place in pages && it.path !in tagPaths }
    return if (newBookmarks.isEmpty() && newTags.isEmpty()) this else copy(bookmarks = bookmarks + newBookmarks, tags = tags + newTags)
}
