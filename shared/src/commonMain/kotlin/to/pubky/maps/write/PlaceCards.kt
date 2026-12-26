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

    /**
     * The cards of [places] read together (one Pinakes lookup), by place: only those the answer
     * settles ([settledCards]), or unreachable when no server answered; [readNames] reads the others
     * one by one with [card]. Null when none was looked up (none it takes, or one that cannot look
     * up several at once).
     */
    suspend fun cards(places: List<String>): SourceAnswer<Map<String, PlaceCardInfo>>? = null
}

/**
 * The places of [asked] that [cards] (a Pinakes lookup's answer for them) settles: a card is the card
 * of each place that is its `uri` or one of its `refs` (the links people referenced that lead to it,
 * also other spellings of the same link). A place no card names is not settled, also when Pinakes
 * does not know it: the lookup says nothing for an unknown link, and a card it gives under another
 * spelling than the one asked (one of more than five spellings, or a link only Pinakes rewrites)
 * cannot be told apart from it, so [card] asks for it on its own.
 */
internal fun settledCards(
    asked: List<String>,
    cards: List<PlaceCardInfo>,
): Map<String, PlaceCardInfo> {
    // A link's own card first, then the first card that lists it among its refs (the lookup keeps the order asked).
    val byLink = cards.reversed().associateBy { it.uri }.toMutableMap()
    cards.forEach { card -> card.refs.forEach { link -> if (link !in byLink) byLink[link] = card } }
    return asked.mapNotNull { place -> byLink[place]?.let { place to it } }.toMap()
}

/**
 * Whether Pinakes' lookup takes [place] among others: one link it refuses (no scheme, or longer than
 * 2048 bytes in UTF-8) makes it refuse the whole lookup, so such a link is read on its own and only
 * its own read fails.
 */
internal fun lookupTakes(place: String): Boolean = LINK_SCHEME.containsMatchIn(place) && place.encodeToByteArray().size <= MAX_LINK_BYTES

private val LINK_SCHEME = Regex("^[A-Za-z][A-Za-z0-9+.-]*:")
private const val MAX_LINK_BYTES = 2048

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
internal fun placesToRead(
    own: OwnData,
    extraPlaces: List<String> = emptyList(),
): List<String> {
    if (own.viewer == null) return emptyList()
    val unplaced = unplacedPlaces(own)
    val places =
        own.saved.filter { it.kept != Kept.Phone }.map { it.place } +
            own.tags.map { it.place } +
            own.lists.filter { it.kept != Kept.Phone }.flatMap { it.items } +
            own.posts.map { it.place } +
            own.typedPosts.map { it.place } +
            extraPlaces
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
 * The cards [cards] gives for [places]: first all together ([PlaceCards.cards], one request for a
 * round), then those it did not settle one by one, [PARALLEL_NAME_READS] at a time. A lookup no server
 * answered counts as the first read of the round that failed, one that was answered as a read that
 * was. A read no server answered
 * for does not stop the round on its own, so one link a server refuses does not keep the places after
 * it from being named; [FAILED_READS_TO_STOP] in a row do (see [NameReads.down]). Until a read is
 * answered, no more than [FAILED_READS_TO_STOP] start, so a Pinakes that is down costs that many reads.
 * The places not read are asked the next time.
 */
internal suspend fun readNames(
    places: List<String>,
    cards: PlaceCards,
): NameReads {
    val together =
        try {
            cards.cards(places)
        } catch (e: CancellationException) {
            throw e
        } catch (
            // A lookup that fails settles nothing, as one no server answered: each place is read on its own.
            @Suppress("TooGenericExceptionCaught") e: Exception,
        ) {
            SourceAnswer.Unreachable
        }
    val settled = (together as? SourceAnswer.Answered)?.value.orEmpty()
    val permits = Semaphore(PARALLEL_NAME_READS)
    // Read and set by the reads on the controller's one thread only.
    // A lookup no server answered is the round's first failed read, so a Pinakes that is down costs no more reads.
    val lookupFailed = together == SourceAnswer.Unreachable
    var started = if (lookupFailed) 1 else 0
    var failedInARow = if (lookupFailed) 1 else 0
    var answered = together is SourceAnswer.Answered
    var stopped = false
    val failed = mutableSetOf<String>()
    val answers =
        coroutineScope {
            places
                .filterNot { it in settled }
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
                                    place to answer.value.name()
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
        names = settled.mapValues { (_, card) -> card.name() } + answers.filterNotNull(),
        failed = failed,
        down = stopped || (!answered && (lookupFailed || failed.isNotEmpty())),
    )
}

/** What [this] card names for the user's own rows: nothing when it is no place, or there is no card. */
private fun PlaceCardInfo?.name(): CardName {
    val card = this?.takeIf { it.isPlace }
    return CardName(card?.name?.trim()?.ifEmpty { null }, card?.point)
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
