package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.URLBuilder
import io.ktor.http.appendPathSegments
import io.ktor.http.isSuccess
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sqrt
import kotlin.time.Duration.Companion.seconds

/** The photos street view walks through: one photo by its id, and the photos around a point. */
interface StreetWalkSource {
    /** The photo [id] with its sequence's steps; answered with null when the first server that answers does not hold it. */
    suspend fun photo(id: String): SourceAnswer<StreetPhoto?>

    /** The photos within [radiusM] of [point]: of every sequence, or only of [sequence]. */
    suspend fun around(
        point: GeoPoint,
        radiusM: Double = JUNCTION_RADIUS_M,
        sequence: String? = null,
    ): SourceAnswer<List<StreetPhoto>>
}

/**
 * Panoramax over HTTP: asks the servers of the list in order ([servers] is read at every question)
 * and moves to the next server when one fails, as [HttpPanoramax] does. The federation's index
 * answers for every instance's photos; an instance only for its own.
 */
class HttpStreetWalk(
    private val client: HttpClient,
    private val servers: () -> List<String>,
) : StreetWalkSource {
    private val fallback = ServerFallback()

    override suspend fun photo(id: String): SourceAnswer<StreetPhoto?> =
        ask { server ->
            ask(panoramaxPhotoUrl(server, id), server).firstOrNull {
                it.id ==
                    id
            }
        }

    override suspend fun around(
        point: GeoPoint,
        radiusM: Double,
        sequence: String?,
    ): SourceAnswer<List<StreetPhoto>> = ask { server -> ask(panoramaxAroundUrl(server, point, radiusM, sequence), server) }

    private suspend fun <T> ask(block: suspend (String) -> T): SourceAnswer<T> = fallback.first(servers(), block)

    private suspend fun ask(
        url: String,
        server: String,
    ): List<StreetPhoto> {
        val response = client.get(url) { header(HttpHeaders.Accept, "application/geo+json") }
        if (!response.status.isSuccess()) {
            val retryAfter = response.headers[HttpHeaders.RetryAfter]?.trim()?.toLongOrNull()
            throw SearchHttpException(response.status.value, retryAfter?.seconds)
        }
        val text = response.bodyAsText()
        return withContext(Dispatchers.Default) { parsePanoramaxPhotos(text, server) }
    }
}

/** Panoramax' search for one photo by its id: the federation and every instance answer it without its sequence's id. */
fun panoramaxPhotoUrl(
    server: String,
    id: String,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("api", "search")
            parameters.append("ids", id)
        }.buildString()

/**
 * Panoramax' search for the photos in a box [radiusM] each way around [point] (its search by distance
 * needs a place to look at), only of [sequence] when given.
 */
fun panoramaxAroundUrl(
    server: String,
    point: GeoPoint,
    radiusM: Double = JUNCTION_RADIUS_M,
    sequence: String? = null,
): String {
    val dLat = radiusM / METRES_PER_DEGREE
    val dLon = dLat / cos(point.lat * PI / 180).coerceAtLeast(0.01)
    val box = listOf(point.lon - dLon, point.lat - dLat, point.lon + dLon, point.lat + dLat).joinToString(",") { it.roundTo(6) }
    return URLBuilder(server)
        .apply {
            appendPathSegments("api", "search")
            parameters.append("bbox", box)
            sequence?.let { parameters.append("collections", it) }
            parameters.append("limit", "$AROUND_ASKED")
        }.buildString()
}

/**
 * The other sequences one can turn into from [photo], as Google Maps' arrows at a junction: of the
 * photos [around] it on other sequences, the nearest of each sequence within [JUNCTION_RADIUS_M], at
 * least [MIN_TURN_DEGREES] from every arrow already shown (two drives along one street would put two
 * arrows on top of each other: the photo's own sequence wins), nearest first, at most [MAX_JUNCTIONS].
 */
fun junctionsOf(
    photo: StreetPhoto,
    around: List<StreetPhoto>,
): List<StreetLink> {
    val from = photo.point ?: return emptyList()
    val taken = photo.links.map { bearingOf(from, it.point) }.toMutableList()
    val nearest = HashMap<String, Pair<StreetPhoto, Double>>()
    for (other in around) {
        val at = other.point ?: continue
        val sequence = other.sequence ?: continue
        if (sequence == photo.sequence || other.id == photo.id) continue
        val metres = distanceM(from, at)
        if (metres > JUNCTION_RADIUS_M || metres < MIN_STEP_M) continue
        val kept = nearest[sequence]
        if (kept == null || metres < kept.second) nearest[sequence] = other to metres
    }
    val junctions = ArrayList<StreetLink>()
    for ((other, _) in nearest.values.sortedBy { it.second }) {
        if (junctions.size == MAX_JUNCTIONS) break
        val at = other.point ?: continue
        val bearing = bearingOf(from, at)
        if (taken.any { angleBetween(it, bearing) < MIN_TURN_DEGREES }) continue
        taken += bearing
        junctions += StreetLink(other.id, at, StreetLinkKind.Other)
    }
    return junctions
}

/** The smaller angle between two bearings, 0 to 180 degrees. */
fun angleBetween(
    a: Double,
    b: Double,
): Double = abs(((a - b) % 360 + 540) % 360 - 180)

/** The distance between two points in metres (flat over a few hundred metres, which is all street view asks). */
internal fun distanceM(
    a: GeoPoint,
    b: GeoPoint,
): Double {
    val dLat = (b.lat - a.lat) * METRES_PER_DEGREE
    val dLon = (b.lon - a.lon) * METRES_PER_DEGREE * cos((a.lat + b.lat) / 2 * PI / 180)
    return sqrt(dLat * dLat + dLon * dLon)
}

/** What street view shows. */
data class StreetWalkState(
    /** The photo shown; null until the first one is known. */
    val photo: StreetPhoto? = null,
    /** Where one can step from [photo]: its sequence's steps and the other sequences at hand. */
    val links: List<StreetLink> = emptyList(),
    /** A step to this photo is on its way: [photo] stays until it is known. */
    val stepping: String? = null,
    /** No server of the list answered the last question. */
    val failed: Boolean = false,
    /** The photo asked for is on no server (deleted, or another list), or no photo is near the point asked. */
    val gone: Boolean = false,
)

/**
 * Street view's walk through Panoramax' photos, for the life of the process: [open] a photo (or the
 * nearest photo to a point with [openNear]), then [step] along its sequence or into another one.
 *
 * A step to a photo already known shows it at once. After each photo shows, its sequence's steps are
 * asked for ahead (and their larger copies handed to [preloadImage]), and the photos around it for
 * the junctions, so a step on usually finds its photo known and its picture loaded. The last
 * [KEPT_PHOTOS] photos and junctions are kept, so a long walk does not grow the memory. A failure of
 * every server marks [ServicePart.StreetPhotos] in [health]; an answer clears it. Call it on the main thread.
 */
class StreetWalk(
    private val source: StreetWalkSource,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
) {
    private val mutableState = MutableStateFlow<StreetWalkState?>(null)
    val state: StateFlow<StreetWalkState?> = mutableState.asStateFlow()

    /** Hands a picture's address to the image loader ahead of a step; the screen's while it shows ([attach]). */
    private var preloadImage: (String) -> Unit = {}

    /** Where the user looks, in degrees from north: kept across steps, a trip to another app and a turn of the phone. */
    var yaw: Double = 0.0

    /** The map style the map shows now, for the minimap; null while it has none. */
    var mapStyle: String? = null

    private val photos = Kept<StreetPhoto>()
    private val junctions = Kept<List<StreetLink>>()

    /** The photos being asked for ahead, so each is asked once. */
    private val asking = HashSet<String>()
    private var job: Job? = null

    /** The questions asked ahead of the user: cancelled by [close]. */
    private val aheadJobs = ArrayList<Job>()

    /** What [retry] asks again. */
    private var lastAsk: (() -> Unit)? = null

    /** Opening [id] turns the view to this point once the photo's own point is known. */
    private var facing: GeoPoint? = null

    /**
     * Opens street view at photo [id] ([known] when the caller has it already, as the place page
     * does), looking at [face] (a place) when given, else where the camera looked.
     */
    fun open(
        id: String,
        face: GeoPoint? = null,
        known: StreetPhoto? = null,
    ) {
        if (known != null && known.id == id && known.links.isNotEmpty()) photos.put(id, known)
        facing = face
        mutableState.value = null
        go(id)
    }

    /**
     * Opens street view at the photo nearest to [point] within [radiusM]: of [sequence] when given (a
     * tap on a sequence's line, which a tap hits from as far as the map's tap slop at its zoom).
     */
    fun openNear(
        point: GeoPoint,
        sequence: String?,
        radiusM: Double = JUNCTION_RADIUS_M,
    ) {
        facing = null
        job?.cancel()
        lastAsk = { openNear(point, sequence, radiusM) }
        mutableState.value = StreetWalkState()
        job =
            scope.launch {
                when (val answer = safely { source.around(point, radiusM, sequence) }) {
                    is SourceAnswer.Answered -> {
                        health?.recovered(ServicePart.StreetPhotos)
                        val nearest = nearestTo(point, answer.value, sequence)
                        if (nearest == null) {
                            mutableState.value = StreetWalkState(gone = true)
                        } else {
                            answer.value.forEach { if (it.links.isNotEmpty()) photos.put(it.id, it) }
                            show(nearest)
                        }
                    }

                    SourceAnswer.Unreachable -> {
                        failed()
                    }
                }
            }
    }

    /** Steps to [link]'s photo. */
    fun step(link: StreetLink) {
        val current = mutableState.value ?: return
        if (current.stepping == link.id) return
        go(link.id)
    }

    /** Asks again what failed. */
    fun retry() {
        lastAsk?.invoke()
    }

    /**
     * The screen shows the walk: pictures go to [preload] ahead of a step, starting with the steps of
     * the photo shown (known before the screen was there). [detach] when it leaves, so the walk
     * holds nothing of the screen.
     */
    fun attach(preload: (String) -> Unit) {
        preloadImage = preload
        for (link in mutableState.value
            ?.photo
            ?.links
            .orEmpty()) {
            photos.peek(link.id)?.let { preload(it.photoUrl) }
        }
    }

    fun detach() {
        preloadImage = {}
    }

    /** Street view closed: nothing more is asked, and what was being asked is dropped. */
    fun close() {
        job?.cancel()
        job = null
        aheadJobs.forEach { it.cancel() }
        aheadJobs.clear()
        asking.clear()
        lastAsk = null
        mutableState.value = null
    }

    private fun go(id: String) {
        job?.cancel()
        lastAsk = { go(id) }
        photos.get(id)?.let { return show(it) }
        mutableState.value = (mutableState.value ?: StreetWalkState()).copy(stepping = id, failed = false, gone = false)
        job =
            scope.launch {
                when (val answer = safely { source.photo(id) }) {
                    is SourceAnswer.Answered -> {
                        health?.recovered(ServicePart.StreetPhotos)
                        val photo = answer.value
                        if (photo == null) {
                            mutableState.value = (mutableState.value ?: StreetWalkState()).copy(stepping = null, gone = true)
                        } else {
                            photos.put(id, photo)
                            show(photo)
                        }
                    }

                    SourceAnswer.Unreachable -> {
                        failed()
                    }
                }
            }
    }

    private fun failed() {
        mutableState.value = (mutableState.value ?: StreetWalkState()).copy(stepping = null, failed = true)
        health?.failed(ServicePart.StreetPhotos)
    }

    private fun show(photo: StreetPhoto) {
        val first = mutableState.value?.photo == null
        if (first) {
            val from = photo.point
            val face = facing
            yaw = if (from != null && face != null && from != face) bearingOf(from, face) else photo.heading ?: yaw
            facing = null
        }
        mutableState.value = StreetWalkState(photo, photo.links + junctions.get(photo.id).orEmpty())
        ahead(photo)
    }

    /** Asks for [photo]'s steps and junctions ahead of the user, and loads the steps' pictures. */
    private fun ahead(photo: StreetPhoto) {
        for (link in photo.links) {
            val known = photos.get(link.id)
            if (known != null) {
                preloadImage(known.photoUrl)
                continue
            }
            if (!asking.add(link.id)) continue
            launchAhead {
                try {
                    val next = (safely { source.photo(link.id) } as? SourceAnswer.Answered)?.value ?: return@launchAhead
                    photos.put(next.id, next)
                    preloadImage(next.photoUrl)
                } finally {
                    asking.remove(link.id)
                }
            }
        }
        val at = photo.point ?: return
        if (junctions.get(photo.id) != null || !asking.add(AROUND_PREFIX + photo.id)) return
        launchAhead {
            try {
                val around = (safely { source.around(at) } as? SourceAnswer.Answered)?.value ?: return@launchAhead
                val found = junctionsOf(photo, around)
                junctions.put(photo.id, found)
                // The turns' photos with their steps, and their pictures loaded: a turn into one shows at once.
                val turns = found.map { it.id }.toSet()
                for (other in around) {
                    if (other.id !in turns) continue
                    if (other.links.isNotEmpty()) photos.put(other.id, other)
                    preloadImage(other.photoUrl)
                }
                val shown = mutableState.value
                if (shown?.photo?.id == photo.id) mutableState.value = shown.copy(links = photo.links + found)
            } finally {
                asking.remove(AROUND_PREFIX + photo.id)
            }
        }
    }

    private fun launchAhead(block: suspend kotlinx.coroutines.CoroutineScope.() -> Unit) {
        aheadJobs.removeAll { !it.isActive }
        aheadJobs += scope.launch(block = block)
    }

    private suspend fun <T> safely(block: suspend () -> SourceAnswer<T>): SourceAnswer<T> =
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Not a server's failure (the fallback takes those): as if none answered, asked again on Try again.
            SourceAnswer.Unreachable
        }

    /** How many photos and junctions the walk holds now: at most [KEPT_PHOTOS] each. */
    internal val keptCount: Int get() = photos.size + junctions.size

    private class Kept<T> {
        private val map = LinkedHashMap<String, T>()
        val size: Int get() = map.size

        fun get(id: String): T? = map.remove(id)?.also { map[id] = it }

        /** Without counting as used. */
        fun peek(id: String): T? = map[id]

        fun put(
            id: String,
            value: T,
        ) {
            map.remove(id)
            map[id] = value
            if (map.size > KEPT_PHOTOS) map.remove(map.keys.first())
        }
    }
}

/** The photo nearest to [point], of [sequence] when one of its photos is within [JUNCTION_RADIUS_M]. */
internal fun nearestTo(
    point: GeoPoint,
    photos: List<StreetPhoto>,
    sequence: String?,
): StreetPhoto? {
    val placed = photos.filter { it.point != null }
    val ofSequence = placed.filter { sequence != null && it.sequence == sequence }
    return (ofSequence.ifEmpty { placed }).minByOrNull { distanceM(point, it.point!!) }
}

private fun Double.roundTo(decimals: Int): String {
    var factor = 1.0
    repeat(decimals) { factor *= 10 }
    return (kotlin.math.round(this * factor) / factor).toString()
}

/** How far street view looks for other sequences, and for a photo near a tapped line, in metres. */
const val JUNCTION_RADIUS_M = 15.0

/** Closer than this, a photo of another sequence is the same spot: no arrow. */
private const val MIN_STEP_M = 1.0

/** Arrows closer than this to each other would cover each other. */
private const val MIN_TURN_DEGREES = 25.0

/** At most this many turns into other sequences at one photo. */
const val MAX_JUNCTIONS = 4

/** Photos and junctions kept for steps back: a walk of a kilometre at 5 m apart holds 64 of 200. */
const val KEPT_PHOTOS = 64

private const val AROUND_ASKED = 50
private const val AROUND_PREFIX = "around:"
private const val METRES_PER_DEGREE = 111_320.0

/** Where street view opens. */
sealed interface StreetViewStart {
    /** At a photo the caller has (a place page's), looking at [face] (the place) when given. */
    data class AtPhoto(
        val photo: StreetPhoto,
        val face: GeoPoint?,
    ) : StreetViewStart

    /** At photo [id] of the map's coverage (a tapped photo's point), looking where its camera looked. */
    data class AtId(
        val id: String,
    ) : StreetViewStart

    /** At the photo nearest to [point] within [radiusM], of [sequence] when given: a tapped line of the map's coverage. */
    data class Near(
        val point: GeoPoint,
        val sequence: String?,
        val radiusM: Double = JUNCTION_RADIUS_M,
    ) : StreetViewStart
}

/** Opens the walk where [start] says. */
fun StreetWalk.start(start: StreetViewStart) {
    when (start) {
        is StreetViewStart.AtPhoto -> open(start.photo.id, start.face, known = start.photo)
        is StreetViewStart.AtId -> open(start.id)
        is StreetViewStart.Near -> openNear(start.point, start.sequence, start.radiusM)
    }
}
