package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.map.MapState
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.net.rememberConnected
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.search.OVERNIGHT_CARD_BATCH_LIMIT
import to.pubky.maps.search.OvernightSpotExtras
import to.pubky.maps.search.OvernightSpotExtrasSession
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.write.TypedDraft

private val OVERNIGHT_FIT_TOP = 196.dp
private val OVERNIGHT_FIT_BOTTOM = 280.dp

/**
 * Supplies preview photos and star ratings for listed Overnight spots: immediately from a stay
 * spot's stays, cached place snapshots and the user's own saved ratings, batched once per search from Pinakes cards
 * when online, and fetched from Mangrove only for a spot the user swiped or tapped to after it
 * rests for one second, once per spot.
 */
@Composable
internal fun rememberOvernightSpotExtras(
    searchState: SearchState?,
    places: PlaceServices?,
    writes: MapWriteConfig,
    offlineMode: Boolean,
): Map<String, OvernightSpotExtras> {
    if (searchState == null || !searchState.overnightView) return emptyMap()
    val connected = rememberConnected()
    val writeController = writes.controller
    val own = writeController?.own?.collectAsStateWithLifecycle()?.value
    // Cache and fetch against unfiltered results so local overnight filter icon toggles never wipe or
    // re-fetch Pinakes/Mangrove previews.
    val sessionKey = searchState.resultsQuery
    val session = remember(sessionKey) { OvernightSpotExtrasSession() }
    val batchSpots = searchState.results.take(OVERNIGHT_CARD_BATCH_LIMIT)
    val urisKey = batchSpots.map { it.place.uri }
    val allSpots = searchState.results
    val allUrisKey = allSpots.map { it.place.uri }
    val shownSpots = searchState.listed
    val shownKey = shownSpots.map { it.place.uri }
    val localExtras =
        remember(shownKey, own, writeController) {
            buildMap {
                if (own != null) {
                    val controller = checkNotNull(writeController)
                    for (spot in shownSpots) {
                        val links =
                            setOfNotNull(spot.place.uri, spot.place.osm?.url)
                                .mapTo(LinkedHashSet()) { controller.normalize(it) }
                        val ratings =
                            own
                                .forPlace(links)
                                .typedPosts
                                .mapNotNull { post -> (post.draft as? TypedDraft.Rating)?.let { it.rating / 2.0 } }
                        if (ratings.isNotEmpty()) {
                            put(
                                spot.place.uri,
                                OvernightSpotExtras(
                                    stars = ratings.average(),
                                    reviewCount = ratings.size,
                                ),
                            )
                        }
                    }
                }
            }
        }
    LaunchedEffect(session, allUrisKey, places) {
        if (places == null) {
            session.loadCachedPreviews(allUrisKey, emptyList()) { null }
        } else {
            session.loadCachedPreviews(allUrisKey, allSpots) { uri -> places.pages.cachedOvernightPreview(uri) }
        }
    }
    val online = !offlineMode && connected
    LaunchedEffect(session, urisKey, places, online) {
        if (!online || places == null || batchSpots.isEmpty()) return@LaunchedEffect
        session.loadCards(urisKey) { uris -> places.data.cards(uris) }
    }
    val openedUri =
        searchState.selected
            ?.place
            ?.uri
            ?.takeIf { searchState.mode == SearchMode.Selected }
    LaunchedEffect(session, openedUri, online) {
        if (online && openedUri != null) session.markOpenedPlace(openedUri)
    }
    val chosenSpot = searchState.chosenOvernightResult
    val cacheReady = session.cacheReadyKey == allUrisKey
    LaunchedEffect(session, chosenSpot?.place?.uri, cacheReady, places, online) {
        val spot = chosenSpot ?: return@LaunchedEffect
        if (!online || places == null || !cacheReady) return@LaunchedEffect
        session.loadMangroveAfterRest(
            spot = spot,
            localHasStars = localExtras[spot.place.uri]?.stars != null,
            fetchRating = { place, card -> places.pages.fetchMangroveRating(place, card) },
        )
    }
    return remember(
        session,
        shownKey,
        localExtras,
        session.cachedExtras,
        session.fetchedCards,
        session.mangroveRatings,
    ) {
        session.extrasFor(shownSpots, localExtras)
    }
}

/**
 * Keeps an explicitly focused Overnight spot (card swipe, pin tap, or Show nearest) visible in the
 * map room above the bottom card once the initial search fit has finished.
 */
@Composable
internal fun OvernightFocusCameraEffect(
    state: SearchState,
    mapState: MapState,
    moves: CameraMoves,
    resultsRoom: () -> DpRect?,
    fittingResults: () -> Boolean,
    onMoved: (Int) -> Unit = {},
) {
    val currentResultsRoom by rememberUpdatedState(resultsRoom)
    val currentFitting by rememberUpdatedState(fittingResults)
    val currentOnMoved by rememberUpdatedState(onMoved)
    val movePick = state.overnightFocusToMove
    val point =
        state.focusedOvernightResult
            ?.place
            ?.point
            ?.takeIf { movePick != null }
    LaunchedEffect(movePick, point, mapState) {
        val pick = movePick ?: return@LaunchedEffect
        val geo = point ?: return@LaunchedEffect
        try {
            // Let SearchResultsFitEffect await the measured card room, launch moves.toFit, and let the
            // fit animation settle before projecting into the room.
            kotlinx.coroutines.yield()
            delay(60)
            snapshotFlow { !currentFitting() && !mapState.isCameraMoving }.first { it }
            val viewportSize = mapState.viewport?.size ?: return@LaunchedEffect
            val room =
                currentResultsRoom()
                    ?: DpRect(
                        left = 48.dp,
                        top = OVERNIGHT_FIT_TOP,
                        right = (viewportSize.width - 48.dp).coerceAtLeast(48.dp),
                        bottom = (viewportSize.height - OVERNIGHT_FIT_BOTTOM).coerceAtLeast(OVERNIGHT_FIT_TOP),
                    )
            val screenPoint = mapState.screenLocationFromPosition(Position(longitude = geo.lon, latitude = geo.lat))
            val targetCentre = keepInViewCentre(screenPoint, room, viewportSize) ?: return@LaunchedEffect
            val target = mapState.positionFromScreenLocation(targetCentre) ?: return@LaunchedEffect
            moves.step(CameraUpdate(center = target))
        } finally {
            currentOnMoved(pick)
        }
    }
}
