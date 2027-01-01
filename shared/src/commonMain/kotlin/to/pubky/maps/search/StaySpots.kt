package to.pubky.maps.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.ResourceView
import to.pubky.maps.write.isBareGeoPoint
import to.pubky.maps.write.parseSleptHerePost

/** The name an Overnight search gives a spot people logged a stay on, a point no map has. */
const val STAY_SPOT_NAME = "Stay spot"

/** The most `geo:` spots of one search whose Posts are read for stays. */
internal const val STAY_SPOTS_CHECKED = 10

/** How many of a spot's newest Posts (replies, and photo posts apart) are read for stays. */
internal const val STAY_POSTS_READ = 20

/** How many spots' Posts are asked of Nexus at once. */
private const val STAY_SPOTS_AT_ONCE = 4

/** A row's line under a stay spot's name: how many stays its Posts hold. */
fun staySpotCountLabel(stays: Int): String = if (stays == 1) "1 stay" else "$stays stays"

/**
 * Where an Overnight search finds the spots people slept at that no map has: the bare `geo:`
 * points on Pubky inside a map area whose Posts hold a **Slept here** stay. Never throws: a server
 * that does not answer leaves the spots out, the search's own sources say what failed.
 */
fun interface StaySpotSource {
    suspend fun spotsIn(box: GeoBox): List<PinakesPlace>
}

/**
 * [StaySpotSource] over Pubky's place data: the places someone referenced in the box (Pinakes, most
 * active first, one page), of those the bare `geo:` points inside it ([isBareGeoPoint], at most
 * [STAY_SPOTS_CHECKED]), their Nexus views (one request), then the newest [STAY_POSTS_READ] replies
 * and photo posts of each spot that has any, [STAY_SPOTS_AT_ONCE] spots at a time. A spot is kept
 * when one of them is a stay as the app writes it ([parseSleptHerePost]); a Post that merely says
 * "Slept here" in other words does not make a point a place to sleep.
 */
class PubkyStaySpots(
    private val data: () -> PlaceData,
) : StaySpotSource {
    override suspend fun spotsIn(box: GeoBox): List<PinakesPlace> =
        try {
            find(box)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            emptyList()
        }

    private suspend fun find(box: GeoBox): List<PinakesPlace> {
        val source = data()
        val page = (source.placesIn(box, cursor = null) as? SourceAnswer.Answered)?.value ?: return emptyList()
        val spots =
            page.places
                .filter { isBareGeoPoint(it.uri) && box.contains(it.lat, it.lon) }
                .distinctBy { it.uri }
                .take(STAY_SPOTS_CHECKED)
        if (spots.isEmpty()) return emptyList()
        val views =
            (source.views(spots.map { it.uri }, viewer = null) as? SourceAnswer.Answered)
                ?.value
                ?.associateBy { it.uri.lowercase() }
                ?: return emptyList()
        val gate = Semaphore(STAY_SPOTS_AT_ONCE)
        val stays =
            coroutineScope {
                spots
                    .map { spot ->
                        async {
                            val view = views[spot.uri.lowercase()] ?: return@async 0
                            gate.withPermit { staysOf(source, view) }
                        }
                    }.awaitAll()
            }
        return spots.zip(stays).mapIndexedNotNull { index, (spot, count) ->
            if (count <= 0) return@mapIndexedNotNull null
            PinakesPlace(
                uri = spot.uri,
                name = STAY_SPOT_NAME,
                point = GeoPoint(spot.lat, spot.lon),
                type = null,
                osm = null,
                collections = 0,
                // After the cards Pinakes answered for the search, in the order it ranked the spots.
                rank = STAY_SPOT_RANK + index,
                stays = count,
            )
        }
    }

    /** How many stays [view]'s newest Posts hold; a stream Nexus does not answer counts none. */
    private suspend fun staysOf(
        source: PlaceData,
        view: ResourceView,
    ): Int {
        val read =
            listOf(false to view.replies, true to view.embeds).flatMap { (embeds, total) ->
                if (total <= 0) return@flatMap emptyList()
                (source.posts(view.id, embeds = embeds, skip = 0, limit = STAY_POSTS_READ) as? SourceAnswer.Answered)?.value.orEmpty()
            }
        return read.distinctBy { it.uri }.count { parseSleptHerePost(it.content) != null }
    }

    private companion object {
        const val STAY_SPOT_RANK = 10_000
    }
}
