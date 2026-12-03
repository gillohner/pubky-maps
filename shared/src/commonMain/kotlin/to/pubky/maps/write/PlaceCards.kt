package to.pubky.maps.write

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.search.SourceAnswer
import kotlin.time.Duration.Companion.days

/**
 * The cards of places the user's homeserver data holds without a name or point: bookmarked, tagged or
 * put in a collection on another phone or in another app, or before the app was installed again, so
 * this phone never opened their page. Read through the place services' Pinakes server list.
 */
fun interface PlaceCards {
    /** [place]'s card ([SourceAnswer.Answered] with null when Pinakes does not know it); unreachable when no server answered. */
    suspend fun card(place: String): SourceAnswer<PlaceCardInfo?>
}

/** What a place's card says for the user's own rows: its name and where it is (either may be missing). */
internal data class CardName(
    val name: String?,
    val point: GeoPoint?,
)

/**
 * The places of the user's homeserver data (bookmarks, tags, items of homeserver collections) whose
 * card this phone still needs, as the core spells them, in the order the pages list them: those it
 * knows no name for, and the bookmarks and collection items it knows no point for ([unplacedPlaces]),
 * which a GPX file and the map's badges leave out. Not a `geo:` place, which its coordinates name and
 * place and which may be a point of the user's own (a dropped pin's), asked of no server; nor what the
 * user keeps on this phone only, which never leaves it.
 */
internal fun placesToRead(own: OwnData): List<String> {
    if (own.viewer == null) return emptyList()
    val unplaced = unplacedPlaces(own)
    val places =
        own.saved.filter { it.kept != Kept.Phone }.map { it.place } +
            own.tags.map { it.place } +
            own.lists.filter { it.kept != Kept.Phone }.flatMap { it.items }
    return places.distinct().filter { (it !in own.names || it in unplaced) && !it.startsWith("geo:", ignoreCase = true) }
}

/** The homeserver bookmarks and homeserver collection items this phone knows no point for. */
internal fun unplacedPlaces(own: OwnData): Set<String> =
    (
        own.saved.filter { it.kept != Kept.Phone && it.point == null }.map { it.place } +
            own.lists
                .filter { it.kept != Kept.Phone }
                .flatMap { it.items }
                .filter { it !in own.points }
    ).toSet()

/**
 * What one round of card reads found: the names and points by place, for each place a server answered
 * (a card that is no place, or none, names nothing), and the places no server answered for, in
 * [failed]. [down] when the round takes it that Pinakes cannot be reached: it stopped asking after
 * [FAILED_READS_TO_STOP] reads in a row failed, or no read was answered at all. Otherwise a place
 * failed on its own: a server refused that one link (Pinakes answers 400 to a link with no scheme or
 * longer than 2048 bytes) or the one read went wrong (a timeout, a 5xx), which the answer does not tell
 * apart.
 */
internal class NameReads(
    val names: Map<String, CardName>,
    val failed: Set<String>,
    val down: Boolean,
)

/**
 * The cards [cards] gives for [places], [PARALLEL_NAME_READS] at a time. A read no server answered
 * for does not stop the round on its own, so one link a server refuses does not keep the places after
 * it from being named; [FAILED_READS_TO_STOP] in a row do (see [NameReads.down]). Until a read is
 * answered, no more than [FAILED_READS_TO_STOP] start, so a Pinakes that is down costs that many reads.
 * The places not read are asked the next time.
 */
internal suspend fun readNames(
    places: List<String>,
    cards: PlaceCards,
): NameReads {
    val permits = Semaphore(PARALLEL_NAME_READS)
    // Read and set by the reads on the controller's one thread only.
    var started = 0
    var failedInARow = 0
    var answered = false
    var stopped = false
    val failed = mutableSetOf<String>()
    val answers =
        coroutineScope {
            places
                .map { place ->
                    async {
                        permits.withPermit {
                            if (stopped || (!answered && started >= FAILED_READS_TO_STOP)) return@withPermit null
                            started++
                            val answer =
                                try {
                                    cards.card(place)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (
                                    // A failing read names nothing, as one no server answered.
                                    @Suppress("TooGenericExceptionCaught") e: Exception,
                                ) {
                                    SourceAnswer.Unreachable
                                }
                            when (answer) {
                                is SourceAnswer.Answered -> {
                                    failedInARow = 0
                                    answered = true
                                    val card = answer.value?.takeIf { it.isPlace }
                                    place to CardName(card?.name?.trim()?.ifEmpty { null }, card?.point)
                                }

                                SourceAnswer.Unreachable -> {
                                    failed += place
                                    if (++failedInARow >= FAILED_READS_TO_STOP) stopped = true
                                    null
                                }
                            }
                        }
                    }
                }.awaitAll()
        }
    return NameReads(
        names = answers.filterNotNull().toMap(),
        failed = failed,
        down = stopped || (!answered && failed.isNotEmpty()),
    )
}

/** Card reads at a time: they share Pinakes with the place pages, the map's Pubky places and the web-page checks. */
private const val PARALLEL_NAME_READS = 3

/**
 * Card reads in a row (in the order they end) that no server answered after which a round stops, also
 * when they were its last: as many as run at once, the reads a Pinakes that is down fails first.
 */
private const val FAILED_READS_TO_STOP = PARALLEL_NAME_READS

/** Places asked in one round; the next round asks the rest once it is done. */
internal const val NAME_READS_PER_ROUND = 50

/**
 * How long a place Pinakes answered with no name, or with no point where one was missing ([unplacedPlaces]),
 * is not asked again ([WriteStore.namelessPlaces]), also over restarts: a cold start would otherwise ask
 * about each of them again (for hundreds of unnamed OSM features or other web pages, bursts sharing
 * Pinakes with the place pages, where a 429 holds back the next server), while a name or point added in
 * OSM since (once Pinakes has it) is asked for at the first start or sign-in after the week.
 */
internal val NAMELESS_KEPT_FOR = 7.days
