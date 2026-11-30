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

/**
 * The cards of places the user's homeserver data holds without a name: bookmarked, tagged or put in a
 * collection on another phone or in another app, or before the app was installed again, so this phone
 * never opened their page. Read through the place services' Pinakes server list.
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
 * The places of the user's homeserver data (bookmarks, tags, items of homeserver collections) this
 * phone knows no name for, as the core spells them, in the order the pages list them. Not a `geo:`
 * place, which its coordinates name and which may be a point of the user's own (a dropped pin's),
 * asked of no server; nor what the user keeps on this phone only, which never leaves it.
 */
internal fun namelessPlaces(own: OwnData): List<String> {
    if (own.viewer == null) return emptyList()
    val places =
        own.saved.filter { it.kept != Kept.Phone }.map { it.place } +
            own.tags.map { it.place } +
            own.lists.filter { it.kept != Kept.Phone }.flatMap { it.items }
    return places.distinct().filter { it !in own.names && !it.startsWith("geo:", ignoreCase = true) }
}

/**
 * The names and points [cards] gives for [places], [PARALLEL_NAME_READS] at a time: by place, for each
 * place a server answered (a card that is no place, or none, names nothing). Stops asking once no
 * server answered: the places not answered are asked again the next time.
 */
internal suspend fun readNames(
    places: List<String>,
    cards: PlaceCards,
): Map<String, CardName> {
    val permits = Semaphore(PARALLEL_NAME_READS)
    // Read and set by the reads on the controller's one thread; on more threads a few reads too many
    // would start, nothing worse.
    var unreachable = false
    val answers =
        coroutineScope {
            places
                .map { place ->
                    async {
                        permits.withPermit {
                            if (unreachable) return@withPermit null
                            val answer =
                                try {
                                    cards.card(place)
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (
                                    // A failing read names nothing; the place is asked again the next time.
                                    @Suppress("TooGenericExceptionCaught") e: Exception,
                                ) {
                                    SourceAnswer.Unreachable
                                }
                            when (answer) {
                                is SourceAnswer.Answered -> {
                                    val card = answer.value?.takeIf { it.isPlace }
                                    place to CardName(card?.name?.trim()?.ifEmpty { null }, card?.point)
                                }

                                SourceAnswer.Unreachable -> {
                                    unreachable = true
                                    null
                                }
                            }
                        }
                    }
                }.awaitAll()
        }
    return answers.filterNotNull().toMap()
}

/** Card reads at a time: they share Pinakes with the place pages, the map's Pubky places and the web-page checks. */
private const val PARALLEL_NAME_READS = 3

/** Places asked in one round; the next round asks the rest once it is done. */
internal const val NAME_READS_PER_ROUND = 50
