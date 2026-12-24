package to.pubky.maps.place

import io.ktor.client.HttpClient
import io.ktor.client.request.get
import io.ktor.client.request.header
import io.ktor.client.statement.bodyAsText
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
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
import to.pubky.maps.search.PinakesLimits
import to.pubky.maps.search.SearchHttpException
import to.pubky.maps.search.ServerFallback
import to.pubky.maps.search.SourceAnswer
import to.pubky.maps.search.parameter
import to.pubky.maps.typed.TypedContent
import to.pubky.maps.typed.TypedPostView
import to.pubky.maps.write.geoLinkPoint
import to.pubky.maps.write.twoDecimals
import kotlin.math.abs
import kotlin.math.sign
import kotlin.math.truncate
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/**
 * A 0.01° × 0.01° (~1.1 km north–south × ~0.76 km in Central Europe) S2 grid cell for Pubky
 * foraging finds. The foraging layer snaps every shown find to its 0.01° square and its picker
 * opens only the canonical 2-decimal `geo:` URI (matching `geo_place_uri`) so multiple foragers'
 * tags add up on one resource.
 */
data class ForagingFindCell(
    val latHundredths: Int,
    val lonHundredths: Int,
) {
    val centerLat: Double get() = (latHundredths * STEP).coerceIn(-90.0, 90.0)
    val centerLon: Double get() = (lonHundredths * STEP).coerceIn(-180.0, 180.0)

    val box: GeoBox
        get() =
            GeoBox(
                west = (centerLon - HALF_STEP).coerceAtLeast(-180.0),
                south = (centerLat - HALF_STEP).coerceAtLeast(-90.0),
                east = (centerLon + HALF_STEP).coerceAtMost(180.0),
                north = (centerLat + HALF_STEP).coerceAtMost(90.0),
            )

    val geoUri: String get() = "geo:${formatCoreHundredths(latHundredths)},${formatCoreHundredths(lonHundredths)}"

    val parentCell: ForagingCell
        get() =
            ForagingCell(
                latTenths = latHundredths.floorDiv(10).coerceIn(-900, 899),
                lonTenths = lonHundredths.floorDiv(10).coerceIn(-1800, 1799),
            )

    val key: String get() = "$latHundredths,$lonHundredths"

    /** Opens this snapped ~1 km grid cell on its public `geo:` place page. */
    fun toPlaceRef(): PlaceRef =
        PlaceRef(
            uri = geoUri,
            name = "Foraging area · ${formatForagingPoint(centerLat, centerLon)}",
            point = GeoPoint(centerLat, centerLon),
            osm = null,
            source = PlaceSource.Map,
        )

    companion object {
        const val STEP = 0.01
        private const val HALF_STEP = STEP / 2.0
    }
}

/** Snaps [lat], [lon] to the 0.01° S2 foraging grid cell (rounding halves away from zero). */
internal fun foragingFindCellOf(
    lat: Double,
    lon: Double,
): ForagingFindCell =
    ForagingFindCell(
        latHundredths = roundToHundredths(lat.coerceIn(-90.0, 90.0)).coerceIn(-9_000, 9_000),
        lonHundredths = roundToHundredths(lon.coerceIn(-180.0, 180.0)).coerceIn(-18_000, 18_000),
    )

private fun roundToHundredths(value: Double): Int {
    val scaled = value * 100.0
    val truncated = truncate(scaled)
    return (if (abs(scaled - truncated) >= 0.5) truncated + sign(scaled) else truncated).toInt()
}

/** Formats integer hundredths without trailing decimal zeros, matching `geo_place_uri`. */
private fun formatCoreHundredths(hundredths: Int): String {
    if (hundredths == 0) return "0"
    val sign = if (hundredths < 0) "-" else ""
    val mag = abs(hundredths)
    val whole = mag / 100
    val frac = mag % 100
    return when {
        frac == 0 -> "$sign$whole"
        frac % 10 == 0 -> "$sign$whole.${frac / 10}"
        else -> "$sign$whole.${frac.toString().padStart(2, '0')}"
    }
}

/** Formats coordinates concisely to two decimal places, e.g. `47.38° N, 8.54° E`. */
internal fun formatForagingPoint(
    lat: Double,
    lon: Double,
): String {
    val ns = if (lat >= 0.0) "N" else "S"
    val ew = if (lon >= 0.0) "E" else "W"
    return "${twoDecimals(abs(lat))}° $ns, ${twoDecimals(abs(lon))}° $ew"
}

/** Aggregated Pubky foraging finds inside one [ForagingFindCell] (~1 km S2 grid area). */
data class ForagingFindArea(
    val cell: ForagingFindCell,
    val count: Int,
    val speciesHints: List<String> = emptyList(),
)

/** Pinakes tags queried for foraging finds (up to Pinakes' 5-tag limit without `match=all`). */
internal val FORAGING_SEARCH_TAGS = listOf("foraging", "mushroom", "chanterelle", "porcini", "morel")

/** Builds Pinakes' `/v1/search` URL for foraging-tagged places inside [bbox]. */
internal fun pinakesForagingSearchUrl(
    server: String,
    bbox: GeoBox,
    limit: Int,
    cursor: String? = null,
): String =
    URLBuilder(server)
        .apply {
            appendPathSegments("v1", "search")
            parameters.append("bbox", bbox.parameter())
            parameters.append("tags", FORAGING_SEARCH_TAGS.joinToString(","))
            parameters.append("type", "Place")
            parameters.append("referenced", "true")
            parameters.append("sort", "activity")
            parameters.append("limit", limit.toString())
            if (cursor != null) parameters.append("cursor", cursor)
        }.buildString()

/** Where the Foraging layer reads Pubky foraging finds inside a bounding box. */
fun interface ForagingFindSource {
    suspend fun findsIn(
        bbox: GeoBox,
        cursor: String?,
    ): SourceAnswer<MapPlacesPage>
}

/** Pinakes over HTTP for foraging-tagged places inside a bounding box. */
class HttpForagingFindSource(
    private val client: HttpClient,
    private val pinakesServers: () -> List<String>,
    private val pinakesLimits: (server: String) -> PinakesLimits? = { null },
    clock: Clock = Clock.System,
) : ForagingFindSource {
    private val fallback = ServerFallback(clock)

    override suspend fun findsIn(
        bbox: GeoBox,
        cursor: String?,
    ): SourceAnswer<MapPlacesPage> =
        fallback.first(pinakesServers()) { server ->
            val limit = pinakesLimits(server)?.searchPage?.coerceAtMost(MAP_PAGE) ?: MAP_PAGE
            val response =
                client.get(pinakesForagingSearchUrl(server, bbox, limit, cursor)) {
                    header(HttpHeaders.Accept, "application/json")
                }
            if (response.status == HttpStatusCode.NotFound) {
                throw SearchHttpException(HttpStatusCode.NotFound.value, null)
            }
            if (!response.status.isSuccess()) {
                val retryAfter =
                    response.headers[HttpHeaders.RetryAfter]
                        ?.trim()
                        ?.toLongOrNull()
                        ?.seconds
                throw SearchHttpException(response.status.value, retryAfter)
            }
            val json = response.bodyAsText()
            withContext(Dispatchers.Default) { parseMapPlaces(json) }
        }

    private companion object {
        const val MAP_PAGE = 500
    }
}

internal const val MAX_TYPED_FIND_AGE_MS = 365L * 86_400_000L

/**
 * Counts Pubky finds per [ForagingFindCell] from Pinakes foraging [places] (using Nexus [viewsByUri]
 * taggers on foraging tags when available, else 1 per place) and recent [typedFinds] (within
 * [maxAgeMs], 12 months by default). Exact coordinates are snapped to 0.01° and never emitted.
 */
internal fun aggregateForagingFinds(
    places: List<MapPlace>,
    viewsByUri: Map<String, ResourceView> = emptyMap(),
    typedFinds: List<TypedPostView> = emptyList(),
    typedPoints: Map<String, GeoPoint> = emptyMap(),
    normalize: (String) -> String = { it },
    nowMs: Long = Clock.System.now().toEpochMilliseconds(),
    maxAgeMs: Long = MAX_TYPED_FIND_AGE_MS,
): List<ForagingFindArea> {
    val cutoff = nowMs - maxAgeMs
    val seenPlacesByCell = LinkedHashMap<ForagingFindCell, MutableSet<String>>()
    val countByCell = LinkedHashMap<ForagingFindCell, Int>()
    val speciesByCell = LinkedHashMap<ForagingFindCell, LinkedHashSet<String>>()

    for (place in places) {
        val cell = foragingFindCellOf(place.lat, place.lon)
        if (!seenPlacesByCell.getOrPut(cell) { LinkedHashSet() }.add(place.uri)) continue
        val viewCount = viewsByUri[place.uri]?.let(::foragingTaggerCount)
        countByCell[cell] = (countByCell[cell] ?: 0) + (viewCount ?: 1)
    }

    val seenTypedByCell = LinkedHashMap<ForagingFindCell, MutableSet<String>>()
    for (post in typedFinds) {
        val found = post.content as? TypedContent.Found ?: continue
        if (post.createdAt < cutoff) continue
        val point = post.point ?: typedPoints[normalize(post.parent)] ?: geoLinkPoint(post.parent) ?: continue
        val cell = foragingFindCellOf(point.lat, point.lon)
        if (seenTypedByCell.getOrPut(cell) { LinkedHashSet() }.add(post.uri)) {
            countByCell[cell] = (countByCell[cell] ?: 0) + 1
        }
        val species = found.common?.trim()?.takeIf { it.isNotEmpty() } ?: found.taxon.trim()
        if (species.isNotEmpty()) {
            speciesByCell.getOrPut(cell) { LinkedHashSet() }.add(species)
        }
    }

    return countByCell.entries
        .map { (cell, count) ->
            ForagingFindArea(
                cell = cell,
                count = count,
                speciesHints = speciesByCell[cell]?.take(MAX_SPECIES_HINTS).orEmpty(),
            )
        }.sortedWith(compareByDescending<ForagingFindArea> { it.count }.thenBy { it.cell.key })
}

private fun foragingTaggerCount(view: ResourceView): Int? {
    val matching = view.tags.filter { it.label.lowercase() in FORAGING_SEARCH_TAGS }
    if (matching.isEmpty()) return null
    val distinctTaggers = matching.flatMapTo(HashSet()) { it.taggers }.size
    val maxTagCount = matching.maxOf { it.count }
    return maxOf(distinctTaggers, maxTagCount).coerceAtLeast(1)
}

private const val MAX_SPECIES_HINTS = 3

/** What the map draws of the Foraging layer's S2 Pubky finds. */
data class ForagingFindsState(
    val cells: List<ForagingFindArea> = emptyList(),
    val zoomedOut: Boolean = true,
    val unreachable: Boolean = false,
)

/**
 * Loads S2 Pubky foraging finds for the Foraging layer from [minZoom] in: queries Pinakes for
 * foraging-tagged places in the expanded 1/16° view grid, merges any recent [TypedContent.Found]
 * posts when typed posts are enabled, and snaps everything to 0.01° (~1 km) grid cells so exact
 * spots never leave the model. Call it on the main thread.
 */
class ForagingFindLayer(
    private val source: ForagingFindSource,
    private val scope: CoroutineScope,
    private val clock: Clock = Clock.System,
    private val maxAge: Duration = 5.minutes,
    private val minZoom: Double = MIN_ZOOM,
    private val viewsSource: (suspend (List<String>) -> SourceAnswer<List<ResourceView>>)? = null,
) {
    private val mutableState = MutableStateFlow(ForagingFindsState())
    val state: StateFlow<ForagingFindsState> = mutableState.asStateFlow()

    private data class Asked(
        val area: GeoBox,
        val zoom: Double,
        val at: Instant,
        val truncated: Boolean,
    )

    private var job: Job? = null
    private var asked: Asked? = null
    private var cachedPlaces: List<MapPlace> = emptyList()
    private var cachedViews: Map<String, ResourceView> = emptyMap()
    private var lastView: GeoBox? = null
    private var lastZoom: Double = 0.0
    private var online = true
    private var shown = false
    private var unreachable = false
    private var serversKey: List<String> = emptyList()
    private var typedFinds: List<TypedPostView> = emptyList()
    private var typedPoints: Map<String, GeoPoint> = emptyMap()
    private var normalize: (String) -> String = { it }

    fun onCameraIdle(
        view: GeoBox,
        zoom: Double,
        online: Boolean = true,
        servers: List<String> = this.serversKey,
        typedFinds: List<TypedPostView> = this.typedFinds,
        typedPoints: Map<String, GeoPoint> = this.typedPoints,
        normalize: (String) -> String = this.normalize,
    ) {
        shown = true
        if (this.serversKey != servers) {
            this.serversKey = servers
            asked = null
            cachedPlaces = emptyList()
            cachedViews = emptyMap()
        }
        this.online = online
        lastView = view
        lastZoom = zoom
        this.typedFinds = typedFinds
        this.typedPoints = typedPoints
        this.normalize = normalize

        if (zoom < minZoom) {
            job?.cancel()
            job = null
            unreachable = false
            mutableState.value = ForagingFindsState(zoomedOut = true)
            return
        }

        if (!online) {
            job?.cancel()
            job = null
            unreachable = false
            emitState(view)
            return
        }

        val last = asked
        val fresh =
            last != null &&
                last.area.contains(view) &&
                clock.now() - last.at < maxAge &&
                !(last.truncated && zoom >= last.zoom + 2)
        if (fresh) {
            emitState(view)
            return
        }

        val area = view.expandedBy(0.5).snappedOutward(GRID_DEGREES)
        val startedAt = clock.now()
        job?.cancel()
        job =
            scope.launch {
                val fetched = fetchArea(area)
                if (!shown || !this@ForagingFindLayer.online) return@launch
                if (fetched == null) {
                    asked = null
                    unreachable = true
                    emitState(lastView ?: view)
                    return@launch
                }
                unreachable = false
                cachedPlaces = fetched.places
                cachedViews = emptyMap()
                emitState(lastView ?: view)
                val views = fetchViews(fetched.places)
                if (!shown || !this@ForagingFindLayer.online) return@launch
                cachedViews = views
                asked = Asked(area, zoom, startedAt, truncated = fetched.truncated)
                if (views.isNotEmpty()) emitState(lastView ?: view)
            }
    }

    /** Updates merged local/followed [typedFinds] while the layer stays visible. */
    fun updateTypedFinds(
        typedFinds: List<TypedPostView>,
        typedPoints: Map<String, GeoPoint>,
        normalize: (String) -> String,
    ) {
        this.typedFinds = typedFinds
        this.typedPoints = typedPoints
        this.normalize = normalize
        val view = lastView ?: return
        if (shown && lastZoom >= minZoom) emitState(view)
    }

    /** Stops drawing and asking; keeps cached cells for when the layer turns back on. */
    fun hide() {
        shown = false
        job?.cancel()
        job = null
        unreachable = false
        mutableState.value = ForagingFindsState(zoomedOut = true)
    }

    fun tryAgain(): Boolean {
        val view = lastView ?: return false
        if (!shown || !online || lastZoom < minZoom) return false
        asked = null
        onCameraIdle(view, lastZoom, online = true)
        return true
    }

    /** Finds currently loaded inside or overlapping the 0.1° [cell]. */
    fun findsInCell(cell: ForagingCell): List<ForagingFindArea> =
        mutableState.value.cells.filter { find ->
            cell.box.overlaps(find.cell.box) || find.cell.parentCell == cell
        }

    private data class FetchedArea(
        val places: List<MapPlace>,
        val truncated: Boolean,
    )

    private suspend fun fetchArea(area: GeoBox): FetchedArea? {
        val collected = ArrayList<MapPlace>()
        var cursor: String? = null
        var truncated = false
        for (page in 0 until MAX_PAGES) {
            val answer =
                try {
                    source.findsIn(area, cursor)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    SourceAnswer.Unreachable
                }
            when (answer) {
                SourceAnswer.Unreachable -> {
                    return if (page == 0) null else FetchedArea(collected, truncated = true)
                }

                is SourceAnswer.Answered -> {
                    collected += answer.value.places
                    val next = answer.value.cursor
                    if (next == null || answer.value.places.isEmpty()) {
                        truncated = next != null
                        break
                    }
                    cursor = next
                    if (page == MAX_PAGES - 1) truncated = true
                }
            }
        }
        return FetchedArea(collected, truncated = truncated)
    }

    private suspend fun fetchViews(places: List<MapPlace>): Map<String, ResourceView> {
        val source = viewsSource ?: return emptyMap()
        val uris = places.map { it.uri }.distinct()
        if (uris.isEmpty()) return emptyMap()
        val out = LinkedHashMap<String, ResourceView>()
        for (batch in uris.chunked(VIEW_BATCH)) {
            val answer =
                try {
                    source(batch)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    SourceAnswer.Unreachable
                }
            if (answer is SourceAnswer.Answered) {
                for (view in answer.value) out[view.uri] = view
            }
        }
        return out
    }

    private fun emitState(view: GeoBox) {
        if (!shown || lastZoom < minZoom) {
            mutableState.value = ForagingFindsState(zoomedOut = true)
            return
        }
        val aggregated =
            aggregateForagingFinds(
                places = cachedPlaces,
                viewsByUri = cachedViews,
                typedFinds = typedFinds,
                typedPoints = typedPoints,
                normalize = normalize,
                nowMs = clock.now().toEpochMilliseconds(),
            ).filter { area -> view.expandedBy(0.5).overlaps(area.cell.box) }
        mutableState.value =
            ForagingFindsState(
                cells = aggregated,
                zoomedOut = false,
                unreachable = online && unreachable,
            )
    }

    companion object {
        const val MIN_ZOOM = 12.0
        const val GRID_DEGREES = 1.0 / 16.0
        const val MAX_PAGES = 2
        private const val VIEW_BATCH = 100
    }
}
