package to.pubky.maps.search

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.datetime.LocalDate
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceData
import to.pubky.maps.place.PlacePost
import to.pubky.maps.place.ResourceView
import to.pubky.maps.place.dateText
import to.pubky.maps.ui.unbrokenFact
import to.pubky.maps.write.SleptHerePost
import to.pubky.maps.write.SleptLevel
import to.pubky.maps.write.SleptQuiet
import to.pubky.maps.write.SleptSurroundings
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
 * What the stays read on a stay spot say, for its row and Overnight card: how many there are, the
 * mean of their stars ([stars], 0.5 to 5, null when no stay gave any) over [rated] stays, the
 * newest night slept there, the small photo of the newest stay with one, and how quiet and how
 * level the spot is as most stays that said so said ([quiet], [level]; a tie goes to the newest of
 * the answers tied, null when no stay said).
 */
data class StaySummary(
    val count: Int,
    val stars: Double? = null,
    val rated: Int = 0,
    val lastNight: LocalDate,
    val photoUrl: String? = null,
    val quiet: SleptQuiet? = null,
    val level: SleptLevel? = null,
    val surroundings: SleptSurroundings? = null,
)

/**
 * The card's words for how quiet, how level and what surroundings a stay spot has ([StaySummary.quiet],
 * [StaySummary.level], [StaySummary.surroundings]), each kept on one line; empty when no stay said.
 */
fun StaySummary.groundTexts(): List<String> =
    listOfNotNull(
        when (quiet) {
            SleptQuiet.Quiet -> "Quiet"
            SleptQuiet.Moderate -> "Some noise"
            SleptQuiet.Noisy -> "Noisy"
            null -> null
        },
        when (level) {
            SleptLevel.Level -> "Level ground"
            SleptLevel.Sloped -> "Sloped"
            null -> null
        },
        when (surroundings) {
            SleptSurroundings.InNature -> "In nature"
            SleptSurroundings.TownOrRoad -> "Town or road"
            null -> null
        },
    ).map(::unbrokenFact)

/** The photo and stars an Overnight card shows for a stay spot, null when its stays give neither. */
fun StaySummary.overnightExtras(): OvernightSpotExtras? =
    if (photoUrl == null && stars == null) null else OvernightSpotExtras(photoUrl = photoUrl, stars = stars, reviewCount = rated)

/**
 * The card's line of the newest night slept at a stay spot: "Last stay 30 Dec 2026", the date kept
 * on one line so a narrow card at a large font breaks only after "Last stay".
 */
fun StaySummary.lastStayText(): String = "Last stay ${unbrokenFact(dateText(lastNight))}"

/** The [StaySummary] of the stays among [posts] (each Post once), or null when none is a stay. */
internal fun staySummaryOf(posts: List<PlacePost>): StaySummary? {
    val stays =
        posts
            .distinctBy { it.uri }
            .mapNotNull { post -> parseSleptHerePost(post.content)?.let { post to it } }
            // Newest night first, then the newest Post of that night.
            .sortedWith(
                compareByDescending<Pair<PlacePost, SleptHerePost>> { it.second.nightDate }.thenByDescending { it.first.indexedAt },
            )
    if (stays.isEmpty()) return null
    val ratings = stays.mapNotNull { it.second.rating }
    return StaySummary(
        count = stays.size,
        stars = ratings.takeIf { it.isNotEmpty() }?.average()?.div(2.0),
        rated = ratings.size,
        lastNight = stays.first().second.nightDate,
        photoUrl = stays.firstNotNullOfOrNull { (post, _) -> post.images.firstOrNull()?.thumbnailUrl },
        quiet = mostSaid(stays.map { it.second.quiet }),
        level = mostSaid(stays.map { it.second.level }),
        surroundings = mostSaid(stays.map { it.second.surroundings }),
    )
}

/** The answer most of [answers] (newest first, null where a stay did not say) give; a tie goes to the newest. */
private fun <T : Any> mostSaid(answers: List<T?>): T? {
    val said = answers.filterNotNull()
    val counts = said.groupingBy { it }.eachCount()
    val most = counts.values.maxOrNull() ?: return null
    return said.first { counts.getValue(it) == most }
}

/**
 * Where an Overnight search finds the spots people slept at that no map has: the bare `geo:`
 * points on Pubky inside a map area whose Posts hold a **Slept here** stay; null when they could not
 * be read (a server that does not answer), so a filter only stays can pass can say so. Never throws:
 * the search's own sources say what failed.
 */
fun interface StaySpotSource {
    suspend fun spotsIn(box: GeoBox): List<PinakesPlace>?
}

/**
 * [StaySpotSource] over Pubky's place data: the places someone referenced in the box (Pinakes, most
 * active first, one page), of those the bare `geo:` points inside it ([isBareGeoPoint], at most
 * [STAY_SPOTS_CHECKED]), their Nexus views (one request), then the newest [STAY_POSTS_READ] replies
 * and photo posts of each spot that has any, [STAY_SPOTS_AT_ONCE] spots at a time. A spot is kept
 * when one of them is a stay as the app writes it ([parseSleptHerePost]), with what its stays say
 * ([StaySummary]); a Post that merely says "Slept here" in other words does not make a point a
 * place to sleep.
 */
class PubkyStaySpots(
    private val data: () -> PlaceData,
) : StaySpotSource {
    override suspend fun spotsIn(box: GeoBox): List<PinakesPlace>? =
        try {
            find(box)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            null
        }

    private suspend fun find(box: GeoBox): List<PinakesPlace>? {
        val source = data()
        val page = (source.placesIn(box, cursor = null) as? SourceAnswer.Answered)?.value ?: return null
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
                ?: return null
        val gate = Semaphore(STAY_SPOTS_AT_ONCE)
        val stays =
            coroutineScope {
                spots
                    .map { spot ->
                        async {
                            val view = views[spot.uri.lowercase()] ?: return@async null
                            gate.withPermit { staysOf(source, view) }
                        }
                    }.awaitAll()
            }
        return spots.zip(stays).mapIndexedNotNull { index, (spot, summary) ->
            if (summary == null) return@mapIndexedNotNull null
            PinakesPlace(
                uri = spot.uri,
                name = STAY_SPOT_NAME,
                point = GeoPoint(spot.lat, spot.lon),
                type = null,
                osm = null,
                collections = 0,
                // After the cards Pinakes answered for the search, in the order it ranked the spots.
                rank = STAY_SPOT_RANK + index,
                stay = summary,
            )
        }
    }

    /** What the stays among [view]'s newest Posts say; a stream Nexus does not answer counts none. */
    private suspend fun staysOf(
        source: PlaceData,
        view: ResourceView,
    ): StaySummary? {
        val read =
            listOf(false to view.replies, true to view.embeds).flatMap { (embeds, total) ->
                if (total <= 0) return@flatMap emptyList()
                (source.posts(view.id, embeds = embeds, skip = 0, limit = STAY_POSTS_READ) as? SourceAnswer.Answered)?.value.orEmpty()
            }
        return staySummaryOf(read)
    }

    private companion object {
        const val STAY_SPOT_RANK = 10_000
    }
}
