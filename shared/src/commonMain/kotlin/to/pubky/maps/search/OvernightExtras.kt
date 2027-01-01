package to.pubky.maps.search

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import to.pubky.maps.place.PlaceCardInfo
import to.pubky.maps.place.PlaceRef

/** How long a swiped or tapped Overnight card must rest before asking Mangrove for its rating. */
internal const val OVERNIGHT_MANGROVE_REST_MS = 1_000L

/** Maximum overnight result spots fetched in one Pinakes preview batch. */
internal const val OVERNIGHT_CARD_BATCH_LIMIT = 20

/**
 * Holds cached Overnight previews, batched Pinakes cards, and one-shot Mangrove ratings for one
 * Overnight browsing session. Never asks Mangrove for an unchosen first card; a card the user
 * swiped or tapped to asks only after resting for [OVERNIGHT_MANGROVE_REST_MS], once, remembering
 * "no reviews" answers too.
 */
@Stable
internal class OvernightSpotExtrasSession {
    var cachedExtras by mutableStateOf<Map<String, OvernightSpotExtras>>(emptyMap())
        private set
    var cacheReadyKey by mutableStateOf<List<String>?>(null)
        private set
    var fetchedCards by mutableStateOf<Map<String, PlaceCardInfo>>(emptyMap())
        private set
    private var requestedCardUris: Set<String> = emptySet()
    var mangroveRatings by mutableStateOf<Map<String, Pair<Int, Double>?>>(emptyMap())
        private set
    private var openedPlaceUris: Set<String> = emptySet()

    fun markOpenedPlace(uri: String) {
        openedPlaceUris = openedPlaceUris + uri
    }

    suspend fun loadCachedPreviews(
        urisKey: List<String>,
        spots: List<SearchResult>,
        readPreview: suspend (String) -> OvernightSpotExtras?,
    ) {
        if (spots.isEmpty()) {
            cacheReadyKey = urisKey
            return
        }
        val existing = cachedExtras
        val missing = spots.filter { it.place.uri !in existing }
        if (missing.isNotEmpty()) {
            val loaded = existing.toMutableMap()
            for (spot in missing) {
                val preview = readPreview(spot.place.uri)
                if (preview != null) loaded[spot.place.uri] = preview
            }
            cachedExtras = loaded
        }
        cacheReadyKey = urisKey
    }

    suspend fun loadCards(
        urisKey: List<String>,
        fetchCards: suspend (List<String>) -> SourceAnswer<List<PlaceCardInfo>>,
    ) {
        val toFetch = urisKey.filter { it !in requestedCardUris }
        if (toFetch.isEmpty()) return
        requestedCardUris = requestedCardUris + toFetch
        when (val answer = fetchCards(toFetch)) {
            is SourceAnswer.Answered -> {
                val byUri = fetchedCards.toMutableMap()
                for (card in answer.value) {
                    byUri[card.uri] = card
                    for (ref in card.refs) if (ref !in byUri) byUri[ref] = card
                }
                fetchedCards = byUri
            }

            SourceAnswer.Unreachable -> {}
        }
    }

    suspend fun loadMangroveAfterRest(
        spot: SearchResult,
        localHasStars: Boolean,
        fetchRating: suspend (PlaceRef, PlaceCardInfo?) -> SourceAnswer<Pair<Int, Double>?>,
    ) {
        val uri = spot.place.uri
        // A stay spot's stars are its stays' ([StaySummary]), and they win over Mangrove's.
        if (spot.stay?.stars != null) return
        if (cachedExtras[uri]?.stars != null || localHasStars || uri in mangroveRatings || uri in openedPlaceUris) {
            return
        }
        delay(OVERNIGHT_MANGROVE_REST_MS)
        if (cachedExtras[uri]?.stars != null || uri in mangroveRatings || uri in openedPlaceUris) {
            return
        }
        when (val answer = fetchRating(spot.place, fetchedCards[uri])) {
            is SourceAnswer.Answered -> {
                mangroveRatings = mangroveRatings + (uri to answer.value)
            }

            SourceAnswer.Unreachable -> {}
        }
    }

    fun extrasFor(
        shownSpots: List<SearchResult>,
        localExtras: Map<String, OvernightSpotExtras>,
    ): Map<String, OvernightSpotExtras> =
        buildMap {
            for (spot in shownSpots) {
                val uri = spot.place.uri
                val merged =
                    mergeOvernightExtras(
                        local = localExtras[uri],
                        cached = cachedExtras[uri],
                        cardImage = fetchedCards[uri]?.image,
                        mangroveRating = mangroveRatings[uri],
                        stay = spot.stay?.overnightExtras(),
                    )
                if (merged != null) put(uri, merged)
            }
        }
}

/**
 * One card's photo and stars: a stay spot's own stays first ([stay], what its page shows under
 * Posts), then the cached page, the Pinakes card's image or Mangrove, then the user's own ratings.
 */
internal fun mergeOvernightExtras(
    local: OvernightSpotExtras?,
    cached: OvernightSpotExtras?,
    cardImage: String?,
    mangroveRating: Pair<Int, Double>?,
    stay: OvernightSpotExtras? = null,
): OvernightSpotExtras? {
    val photoUrl = stay?.photoUrl ?: cached?.photoUrl ?: cardImage ?: local?.photoUrl
    val stars = stay?.stars ?: cached?.stars ?: mangroveRating?.second ?: local?.stars
    val reviewCount =
        when {
            stay?.stars != null -> stay.reviewCount
            cached?.stars != null -> cached.reviewCount
            mangroveRating != null -> mangroveRating.first
            local?.stars != null -> local.reviewCount
            else -> 0
        }
    if (photoUrl == null && stars == null) return null
    return OvernightSpotExtras(photoUrl = photoUrl, stars = stars, reviewCount = reviewCount)
}
