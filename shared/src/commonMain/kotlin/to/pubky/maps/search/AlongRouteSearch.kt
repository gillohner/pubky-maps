package to.pubky.maps.search

import androidx.compose.ui.graphics.vector.ImageVector
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.OsmFuelCandidate
import to.pubky.maps.fuel.availableFuelGrades
import to.pubky.maps.fuel.matchFuelStations
import to.pubky.maps.fuel.preferredFuelGradeForQuery
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.ChargerStatusLookup
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.isFuelStation
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.cumulativeMeters
import to.pubky.maps.routing.distanceToSegmentMeters
import to.pubky.maps.routing.metersBetween
import to.pubky.maps.ui.AppIcons
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt

/** Maximum distance ahead along the remaining route searched for along-route stops (30 km). */
internal const val CORRIDOR_LOOKAHEAD_METERS = 30_000.0

/** Maximum perpendicular distance from the route polyline for a candidate stop. */
internal const val CORRIDOR_RADIUS_METERS = 2_500.0

/** Fallback perpendicular distance when no match falls inside [CORRIDOR_RADIUS_METERS]. */
internal const val MAX_CORRIDOR_RADIUS_METERS = 5_000.0

private const val CORRIDOR_SAMPLES = 10
private const val MAX_ALONG_RESULTS = 12
internal const val MAX_DETOUR_CANDIDATES = 6
private const val METERS_PER_DEGREE_LAT = 111_000.0
internal const val DETOUR_STEP_METERS = 300.0
private const val NARROW_BAND_RADIUS_METERS = 300
private const val WIDE_BAND_RADIUS_METERS = 2_500
private const val NARROW_BAND_LIMIT = 100
private const val WIDE_NEAR_LIMIT = 100
private const val WIDE_FAR_LIMIT = 60

private data class CorridorBandSpec(
    val startMeters: Double,
    val endMeters: Double,
    val samples: Int,
    val radiusMeters: Int,
    val limit: Int,
)

private val CORRIDOR_BAND_SPECS =
    listOf(
        CorridorBandSpec(0.0, 1_000.0, samples = 11, radiusMeters = NARROW_BAND_RADIUS_METERS, limit = NARROW_BAND_LIMIT),
        CorridorBandSpec(1_000.0, 3_000.0, samples = 14, radiusMeters = NARROW_BAND_RADIUS_METERS, limit = NARROW_BAND_LIMIT),
        CorridorBandSpec(3_000.0, 10_000.0, samples = 24, radiusMeters = NARROW_BAND_RADIUS_METERS, limit = NARROW_BAND_LIMIT),
        CorridorBandSpec(0.0, 3_000.0, samples = 6, radiusMeters = WIDE_BAND_RADIUS_METERS, limit = WIDE_NEAR_LIMIT),
        CorridorBandSpec(3_000.0, 10_000.0, samples = 6, radiusMeters = WIDE_BAND_RADIUS_METERS, limit = WIDE_FAR_LIMIT),
        CorridorBandSpec(10_000.0, CORRIDOR_LOOKAHEAD_METERS, samples = 8, radiusMeters = WIDE_BAND_RADIUS_METERS, limit = WIDE_FAR_LIMIT),
    )

/** One distance band of a route corridor with its sampled polyline, search radius, and Overpass result limit. */
data class CorridorBand(
    val points: List<GeoPoint>,
    val radiusMeters: Int,
    val limit: Int,
)

/** Big one-tap category tiles offered when searching along the route during guidance. */
enum class AlongRouteTile(
    val label: String,
    val query: String,
    val tags: List<OsmTag>,
    val allowsUnnamed: Boolean = false,
) {
    Fuel("Fuel", "fuel", listOf(OsmTag("amenity", "fuel"))),
    Charging("Charging", "charging", listOf(OsmTag("amenity", "charging_station")), allowsUnnamed = true),
    Food("Food", "food", listOf(OsmTag("amenity", "restaurant"), OsmTag("amenity", "fast_food"))),
    Coffee("Coffee", "coffee", listOf(OsmTag("amenity", "cafe"))),
    Toilets("Toilets", "toilets", listOf(OsmTag("amenity", "toilets")), allowsUnnamed = true),
    Parking("Parking", "parking", listOf(OsmTag("amenity", "parking")), allowsUnnamed = true),
    Groceries("Groceries", "groceries", listOf(OsmTag("shop", "supermarket"), OsmTag("shop", "convenience"))),

    /** Motorhome sites, campsites, and car parks that allow motorhomes to park ([OVERNIGHT_CATEGORY]). */
    Overnight("Overnight", "overnight", OVERNIGHT_CATEGORY.tags, allowsUnnamed = true),
    ;

    fun category(): SearchCategory =
        if (this == Overnight) {
            OVERNIGHT_CATEGORY
        } else {
            searchCategoryForTags(tags).copy(allowsUnnamed = allowsUnnamed)
        }

    fun icon(): ImageVector =
        when (this) {
            Fuel -> PlaceKind.Fuel.icon
            Charging -> AppIcons.Bolt
            Food -> AppIcons.Restaurant
            Coffee -> PlaceKind.Cafe.icon
            Toilets -> AppIcons.Wc
            Parking -> AppIcons.LocalParking
            Groceries -> PlaceKind.Supermarket.icon
            Overnight -> AppIcons.RvHookup
        }
}

/** One place found along the remaining route with its perpendicular offset and routing detour time. */
data class AlongRoutePlace(
    val result: SearchResult,
    val detourMeters: Double,
    val alongMeters: Double,
    val detourSeconds: Double? = null,
    val fuelPrices: FuelStationPrices? = null,
)

/** Current state of the along-route stop search opened during guidance. */
data class AlongRouteState(
    val open: Boolean = false,
    val query: String = "",
    val activeTile: AlongRouteTile? = null,
    val loading: Boolean = false,
    val computingDetours: Boolean = false,
    val results: List<AlongRoutePlace> = emptyList(),
    val unreachable: Boolean = false,
    val sortByCheapest: Boolean = false,
    val availableFuelGrades: List<FuelGrade> = emptyList(),
    val activeFuelGrade: FuelGrade? = null,
    val fuelPricesFailed: Boolean = false,
    val fuelUnavailableCountries: Set<String> = emptySet(),
)

/**
 * Sources needed to search along a guided route's corridor (online Overpass/Pinakes/Photon plus
 * kept offline places and opening hours).
 */
class AlongRouteSearch(
    val placeSearch: PlaceSearch,
    val offline: OfflinePlaceSearch? = null,
    val hours: KeptOpeningHours? = null,
    val viewer: () -> String? = { null },
    val languagesFor: (SearchArea) -> List<String> = { area -> CountryLanguages.languagesForIfLoaded(area.centre, "en") },
    val fuelPrices: FuelPriceLookup? = null,
    val chargerStatus: ChargerStatusLookup? = null,
    val io: CoroutineDispatcher = Dispatchers.IO,
)

/**
 * Coordinates along-route searches during guidance: shows category tiles first (never typing first),
 * searches only in a corridor around the remaining route, displays distance immediately, and refines
 * ordering and extra minutes (`+4 min`) from the routing server.
 */
class AlongRouteController(
    private val sources: AlongRouteSearch,
    private val detourSeconds: suspend (List<GeoPoint>) -> List<Double?>,
    private val scope: CoroutineScope,
) {
    private val _state = MutableStateFlow(AlongRouteState())
    val state: StateFlow<AlongRouteState> = _state.asStateFlow()

    private var job: Job? = null
    private var detourJob: Job? = null
    private var allCorridorHits: List<AlongRoutePlace> = emptyList()

    fun open() {
        job?.cancel()
        job = null
        detourJob?.cancel()
        detourJob = null
        allCorridorHits = emptyList()
        _state.value = AlongRouteState(open = true)
    }

    fun close() {
        job?.cancel()
        job = null
        detourJob?.cancel()
        detourJob = null
        allCorridorHits = emptyList()
        _state.value = AlongRouteState()
    }

    fun backToTiles() {
        job?.cancel()
        job = null
        detourJob?.cancel()
        detourJob = null
        allCorridorHits = emptyList()
        _state.value = AlongRouteState(open = true)
    }

    /** Toggles sorting along-route fuel results by cheapest price for the active fuel grade. */
    fun toggleCheapestFuel() {
        val current = _state.value
        if (current.availableFuelGrades.isEmpty()) return
        val nextCheapest = !current.sortByCheapest
        val grade = current.activeFuelGrade ?: current.availableFuelGrades.first()
        val reordered = orderCorridorResults(allCorridorHits, nextCheapest, grade).take(MAX_ALONG_RESULTS)
        _state.value = current.copy(sortByCheapest = nextCheapest, activeFuelGrade = grade, results = reordered)
        refreshMissingDetours(reordered)
    }

    /** Selects which fuel grade to highlight and compare prices for along the route. */
    fun setFuelGrade(grade: FuelGrade) {
        val current = _state.value
        if (grade !in current.availableFuelGrades) return
        val reordered = orderCorridorResults(allCorridorHits, current.sortByCheapest, grade).take(MAX_ALONG_RESULTS)
        _state.value = current.copy(activeFuelGrade = grade, results = reordered)
        if (current.sortByCheapest) refreshMissingDetours(reordered)
    }

    private fun refreshMissingDetours(shown: List<AlongRoutePlace>) {
        detourJob?.cancel()
        detourJob = null
        val needs = shown.take(MAX_DETOUR_CANDIDATES).filter { it.detourSeconds == null && it.result.place.point != null }
        if (needs.isEmpty()) return
        val activeQuery = _state.value.query
        detourJob =
            scope.launch {
                val points = needs.mapNotNull { it.result.place.point }
                val extra =
                    try {
                        detourSeconds(points)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@launch
                    }
                val detourByUri =
                    needs
                        .mapIndexedNotNull { i, item ->
                            extra.getOrNull(i)?.let { item.result.place.uri to it }
                        }.toMap()
                if (detourByUri.isEmpty()) return@launch
                val cur = _state.value
                if (!cur.open || cur.query != activeQuery || allCorridorHits.isEmpty()) return@launch
                allCorridorHits =
                    allCorridorHits.map { item ->
                        val sec = detourByUri[item.result.place.uri]
                        if (sec != null) item.copy(detourSeconds = sec) else item
                    }
                val updated = orderCorridorResults(allCorridorHits, cur.sortByCheapest, cur.activeFuelGrade).take(MAX_ALONG_RESULTS)
                _state.value = cur.copy(results = updated)
            }
    }

    fun pickTile(
        tile: AlongRouteTile,
        directions: Directions,
    ) {
        runSearch(query = tile.label, tile = tile, directions = directions)
    }

    fun searchText(
        text: String,
        directions: Directions,
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            backToTiles()
            return
        }
        runSearch(query = trimmed, tile = null, directions = directions)
    }

    private fun runSearch(
        query: String,
        tile: AlongRouteTile?,
        directions: Directions,
    ) {
        val route = (directions.status as? RouteStatus.Found)?.route
        val ahead =
            if (route != null) {
                routePointsAhead(route, directions.progress, directions.position)
            } else {
                listOfNotNull(directions.position, directions.place)
            }
        if (ahead.isEmpty()) return
        val bands = corridorBands(ahead)
        val box = corridorBox(ahead, CORRIDOR_RADIUS_METERS)
        val centre = ahead.first()
        val halfDiag =
            maxOf(
                distanceMeters(centre, GeoPoint(box.north, box.east)),
                CORRIDOR_RADIUS_METERS,
            )
        val area = SearchArea(centre = centre, zoom = 13.0, halfDiagonalMeters = halfDiag, view = box)
        job?.cancel()
        detourJob?.cancel()
        detourJob = null
        _state.value =
            AlongRouteState(
                open = true,
                query = query,
                activeTile = tile,
                loading = true,
                computingDetours = false,
                results = emptyList(),
                unreachable = false,
            )
        job =
            scope.launch {
                val category =
                    tile?.category() ?: run {
                        CategoryPresets.ensureLoaded(sources.io)
                        CountryLanguages.ensureLoaded(sources.io)
                        searchCategoryIfLoaded(query, sources.languagesFor(area))
                    }
                if (category != null) sources.placeSearch.resetOverpassErrors()
                val viewer = sources.viewer()
                val fuelLookup = sources.fuelPrices
                val fuelTask =
                    if (fuelLookup != null &&
                        (tile == AlongRouteTile.Fuel || category?.tags?.any { it.key == "amenity" && it.value == "fuel" } == true)
                    ) {
                        async {
                            val countries = fuelLookup.countriesForPoints(ahead)
                            if (countries.isEmpty()) null else fuelLookup.loadCountries(countries)
                        }
                    } else {
                        null
                    }
                val fetched =
                    coroutineScope {
                        if (category != null) {
                            val ovp =
                                async {
                                    sources.placeSearch.overpassCorridor(
                                        category,
                                        bands,
                                        box,
                                        centre,
                                    )
                                }
                            val pin = async { sources.placeSearch.pinakes(query, area, viewer, within = box) }
                            val off = async { sources.offline?.searchCategoryByRules(category, area) }
                            FetchedCorridor(
                                photon = null,
                                pinakes = pin.await(),
                                overpass = ovp.await(),
                                offline = off.await(),
                            )
                        } else {
                            val pho = async { sources.placeSearch.photon(query, area, within = box) }
                            val pin = async { sources.placeSearch.pinakes(query, area, viewer, within = box) }
                            val off =
                                async {
                                    try {
                                        sources.offline?.search(query, area)
                                    } catch (e: CancellationException) {
                                        throw e
                                    } catch (_: Exception) {
                                        null
                                    }
                                }
                            FetchedCorridor(
                                photon = pho.await(),
                                pinakes = pin.await(),
                                overpass = null,
                                offline = off.await(),
                            )
                        }
                    }
                val photon = fetched.photon.valueOrEmpty()
                val pinakes = fetched.pinakes.pinakesItemsOrEmpty()
                val offlineAll = fetched.overpass.valueOrEmpty() + fetched.offline.orEmpty()
                val kept = sources.hours.readDetails(photon.map { it.osm } + pinakes.map { it.osm } + offlineAll.map { it.osm })
                // "Overnight" leaves out the car parks that do not say motorhomes may park there.
                val mergedOffline = if (category == null) offlineAll else offlineAll.admittedBy(category, kept.facts)
                val merged =
                    SearchRanking.merge(
                        photon = photon,
                        pinakes = pinakes,
                        offline = mergedOffline,
                    )
                val withFacts = merged.map { it.withFacts(kept.facts, kept.hours, kept.askedPlugs) }
                val hasCharging =
                    tile == AlongRouteTile.Charging ||
                        category?.tags?.any { it.key == "amenity" && it.value == "charging_station" } == true
                val chargerIndex =
                    if (hasCharging) {
                        sources.chargerStatus?.loadIndexForPoints(ahead)?.index
                    } else {
                        null
                    }
                val withLiveStatus =
                    if (chargerIndex != null) {
                        withContext(sources.io) {
                            attachChargerStatus(
                                rows = withFacts,
                                index = chargerIndex,
                                viewBox = null,
                                appendUnmatched = false,
                            )
                        }
                    } else {
                        withFacts
                    }
                val fuelAnswer = fuelTask?.await()
                val fuelCountries = fuelAnswer?.countries.orEmpty()
                val fuelUnavailable = fuelAnswer?.unavailableCountries.orEmpty()
                val fuelFailed = fuelAnswer?.failed == true
                val (availableGrades, activeGrade, corridorHits) =
                    if (fuelCountries.isNotEmpty()) {
                        withContext(sources.io) {
                            val withFuel = attachCorridorFuelPrices(withLiveStatus, fuelCountries, ahead)
                            val grades = availableFuelGrades(withFuel.mapNotNull { it.fuelPrices })
                            val active =
                                preferredFuelGradeForQuery(
                                    query,
                                    grades,
                                    category?.requiredFacts?.keys.orEmpty() +
                                        category
                                            ?.tags
                                            ?.map { "${it.key}=${it.value}" }
                                            ?.toSet()
                                            .orEmpty(),
                                )
                            val hits = rankCorridorCandidates(withFuel, ahead).map { it.copy(fuelPrices = it.result.fuelPrices) }
                            Triple(grades, active, hits)
                        }
                    } else {
                        val hits = rankCorridorCandidates(withLiveStatus, ahead).map { it.copy(fuelPrices = it.result.fuelPrices) }
                        Triple(emptyList(), null, hits)
                    }
                allCorridorHits = corridorHits
                val queriedOnline = listOfNotNull(fetched.photon, fetched.pinakes, fetched.overpass)
                val allOnlineDown = queriedOnline.isNotEmpty() && queriedOnline.all { it is SourceAnswer.Unreachable }
                val initialTop = corridorHits.take(MAX_ALONG_RESULTS)
                val needsDetours = initialTop.take(MAX_DETOUR_CANDIDATES)
                _state.value =
                    AlongRouteState(
                        open = true,
                        query = query,
                        activeTile = tile,
                        loading = false,
                        computingDetours = needsDetours.isNotEmpty(),
                        results = initialTop,
                        unreachable = initialTop.isEmpty() && allOnlineDown && fetched.offline.isNullOrEmpty(),
                        availableFuelGrades = availableGrades,
                        activeFuelGrade = activeGrade,
                        fuelPricesFailed = fuelFailed,
                        fuelUnavailableCountries = fuelUnavailable,
                    )
                if (needsDetours.isEmpty()) return@launch
                val candidatePoints = needsDetours.mapNotNull { it.result.place.point }
                val extraSeconds =
                    try {
                        detourSeconds(candidatePoints)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        List(candidatePoints.size) { null }
                    }
                val detourByUri =
                    needsDetours
                        .mapIndexedNotNull { index, place ->
                            extraSeconds.getOrNull(index)?.let { place.result.place.uri to it }
                        }.toMap()
                allCorridorHits =
                    allCorridorHits.map { place ->
                        val sec = detourByUri[place.result.place.uri]
                        if (sec != null) place.copy(detourSeconds = sec) else place
                    }
                val cur = _state.value
                val updated = orderCorridorResults(allCorridorHits, cur.sortByCheapest, cur.activeFuelGrade).take(MAX_ALONG_RESULTS)
                _state.value =
                    cur.copy(
                        computingDetours = false,
                        results = updated,
                    )
            }
    }

    private data class FetchedCorridor(
        val photon: SourceAnswer<List<PhotonPlace>>?,
        val pinakes: SourceAnswer<PinakesAnswer>,
        val overpass: SourceAnswer<List<OfflinePlace>>?,
        val offline: List<OfflinePlace>?,
    )
}

private fun SourceAnswer<PinakesAnswer>.pinakesItemsOrEmpty(): List<PinakesPlace> =
    when (this) {
        is SourceAnswer.Answered -> value.items
        SourceAnswer.Unreachable -> emptyList()
    }

private fun <T> SourceAnswer<List<T>>?.valueOrEmpty(): List<T> =
    when (this) {
        is SourceAnswer.Answered -> value
        SourceAnswer.Unreachable, null -> emptyList()
    }

private fun SearchResult.withHours(hours: Map<OsmId, String>): SearchResult {
    val osm = place.osm ?: return this
    val found = hours[osm] ?: return this
    return copy(openingHours = found)
}

/**
 * Extracts the remaining points of [route] ahead of [progress] / [position] up to [maxMeters],
 * keeping at least two points when available.
 */
internal fun routePointsAhead(
    route: Route,
    progress: RouteProgress?,
    position: GeoPoint? = null,
    maxMeters: Double = CORRIDOR_LOOKAHEAD_METERS,
): List<GeoPoint> {
    val pts = route.points
    if (pts.isEmpty()) return emptyList()
    val startSegment = (progress?.segment ?: 0).coerceIn(0, pts.lastIndex)
    val out = ArrayList<GeoPoint>()
    out += position ?: pts[startSegment]
    var acc = 0.0
    for (i in (startSegment + 1)..pts.lastIndex) {
        val prev = out.last()
        val next = pts[i]
        val seg = metersBetween(prev, next)
        if (acc + seg > maxMeters && out.size >= 1) {
            val fraction = ((maxMeters - acc) / seg).coerceIn(0.0, 1.0)
            out += GeoPoint(prev.lat + fraction * (next.lat - prev.lat), prev.lon + fraction * (next.lon - prev.lon))
            break
        }
        out += next
        acc += seg
    }
    if (out.size == 1 && pts.size >= 2) out += pts.last()
    return out
}

/** Downsamples [points] to at most [maxSamples] evenly spaced points along its length. */
internal fun samplePolyline(
    points: List<GeoPoint>,
    maxSamples: Int = CORRIDOR_SAMPLES,
): List<GeoPoint> {
    if (points.size <= maxSamples || maxSamples < 2) return points
    val along = cumulativeMeters(points)
    val total = along.last()
    if (total <= 0.0) return listOf(points.first(), points.last())
    val out = ArrayList<GeoPoint>(maxSamples)
    out += points.first()
    for (k in 1 until maxSamples - 1) {
        val target = total * k / (maxSamples - 1)
        var seg = 0
        while (seg < along.size - 2 && along[seg + 1] < target) seg++
        val segLen = along[seg + 1] - along[seg]
        val t = if (segLen <= 0.0) 0.0 else ((target - along[seg]) / segLen).coerceIn(0.0, 1.0)
        val a = points[seg]
        val b = points[seg + 1]
        out += GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
    }
    out += points.last()
    return out
}

/** Bounding box enclosing [points] expanded by [bufferMeters] on every side. */
internal fun corridorBox(
    points: List<GeoPoint>,
    bufferMeters: Double = CORRIDOR_RADIUS_METERS,
): GeoBox {
    val minLat = points.minOf { it.lat }
    val maxLat = points.maxOf { it.lat }
    val minLon = points.minOf { it.lon }
    val maxLon = points.maxOf { it.lon }
    val midLat = (minLat + maxLat) / 2.0
    val dLat = bufferMeters / METERS_PER_DEGREE_LAT
    val cosLat = cos(midLat * PI / 180.0).coerceAtLeast(0.2)
    val dLon = bufferMeters / (METERS_PER_DEGREE_LAT * cosLat)
    return GeoBox(
        west = (minLon - dLon).coerceAtLeast(-180.0),
        south = (minLat - dLat).coerceAtLeast(-89.9),
        east = (maxLon + dLon).coerceAtMost(180.0),
        north = (maxLat + dLat).coerceAtMost(89.9),
    )
}

/** Returns `(perpendicularMeters, alongMeters)` from [point] to the closest point on [polyline]. */
internal fun distanceToPolylineMeters(
    point: GeoPoint,
    polyline: List<GeoPoint>,
): Pair<Double, Double> {
    if (polyline.isEmpty()) return Double.MAX_VALUE to 0.0
    if (polyline.size == 1) return metersBetween(point, polyline[0]) to 0.0
    val along = cumulativeMeters(polyline)
    var bestDist = Double.MAX_VALUE
    var bestAlong = 0.0
    for (i in 0 until polyline.size - 1) {
        val (dist, t) = distanceToSegmentMeters(point, polyline[i], polyline[i + 1])
        if (dist < bestDist) {
            bestDist = dist
            bestAlong = along[i] + t * (along[i + 1] - along[i])
        }
    }
    return bestDist to bestAlong
}

/**
 * Splits [ahead] into narrow 300 m bands (0–1 km, 1–3 km, 3–10 km with dense polyline samples)
 * followed by wider 2.5 km bands (0–3 km, 3–10 km, 10–30 km) so dense cities return places closest
 * to the route first without cutting in tile order.
 */
internal fun corridorBands(ahead: List<GeoPoint>): List<CorridorBand> {
    if (ahead.isEmpty()) return emptyList()
    if (ahead.size == 1) {
        return listOf(
            CorridorBand(ahead, NARROW_BAND_RADIUS_METERS, NARROW_BAND_LIMIT),
            CorridorBand(ahead, WIDE_BAND_RADIUS_METERS, WIDE_NEAR_LIMIT),
        )
    }
    val along = cumulativeMeters(ahead)
    val total = along.last()
    if (total <= 0.0) {
        val single = listOf(ahead.first())
        return listOf(
            CorridorBand(single, NARROW_BAND_RADIUS_METERS, NARROW_BAND_LIMIT),
            CorridorBand(single, WIDE_BAND_RADIUS_METERS, WIDE_NEAR_LIMIT),
        )
    }
    return CORRIDOR_BAND_SPECS.mapNotNull { spec ->
        if (spec.startMeters >= total) return@mapNotNull null
        val sliced = slicePolyline(ahead, along, spec.startMeters, minOf(spec.endMeters, total))
        if (sliced.isEmpty()) return@mapNotNull null
        CorridorBand(samplePolyline(sliced, spec.samples), spec.radiusMeters, spec.limit)
    }
}

private fun slicePolyline(
    points: List<GeoPoint>,
    along: DoubleArray,
    startMeters: Double,
    endMeters: Double,
): List<GeoPoint> {
    if (points.size < 2 || startMeters >= endMeters) return emptyList()
    val out = ArrayList<GeoPoint>()

    fun addUnique(pt: GeoPoint) {
        if (out.isEmpty() || out.last() != pt) out += pt
    }
    addUnique(pointAtDistance(points, along, startMeters))
    for (i in 1 until points.lastIndex) {
        if (along[i] > startMeters && along[i] < endMeters) addUnique(points[i])
    }
    addUnique(pointAtDistance(points, along, endMeters))
    return out
}

private fun pointAtDistance(
    points: List<GeoPoint>,
    along: DoubleArray,
    targetMeters: Double,
): GeoPoint {
    val total = along.last()
    if (targetMeters <= 0.0 || total <= 0.0) return points.first()
    if (targetMeters >= total) return points.last()
    var i = 0
    while (i < along.size - 2 && along[i + 1] < targetMeters) i++
    val seg = along[i + 1] - along[i]
    val t = if (seg <= 0.0) 0.0 else ((targetMeters - along[i]) / seg).coerceIn(0.0, 1.0)
    val a = points[i]
    val b = points[i + 1]
    return GeoPoint(a.lat + t * (b.lat - a.lat), a.lon + t * (b.lon - a.lon))
}

/** Groups perpendicular detours into steps where places within [DETOUR_STEP_METERS] rank equally. */
internal fun detourStep(detourMeters: Double): Int =
    if (detourMeters <= DETOUR_STEP_METERS) 0 else ((detourMeters - 1e-6) / DETOUR_STEP_METERS).toInt()

private fun detourMinutes(detourSeconds: Double?): Int? = detourSeconds?.let { (it / 60.0).roundToInt() }

private fun attachCorridorFuelPrices(
    rows: List<SearchResult>,
    countries: Map<String, to.pubky.maps.fuel.LoadedFuelCountry>,
    ahead: List<GeoPoint>,
): List<SearchResult> {
    if (countries.isEmpty()) return rows
    val candidates =
        rows.mapNotNull { row ->
            val pt = row.place.point ?: return@mapNotNull null
            if (!row.isFuelStation) return@mapNotNull null
            OsmFuelCandidate(
                key = row.place.uri,
                point = pt,
                name = row.place.name,
                brand = row.place.facts["brand"],
                operator = row.place.facts["operator"],
            )
        }
    val matchResult =
        matchFuelStations(
            osmCandidates = candidates,
            countries = countries,
            unmatchedPoints = ahead,
            unmatchedRadiusMeters = MAX_CORRIDOR_RADIUS_METERS,
            includeUnmatched = true,
        )
    val enriched =
        rows.map { row ->
            val matched = matchResult.matchedByOsmKey[row.place.uri]
            if (matched != null) row.copy(fuelPrices = matched) else row
        }
    val unmatched =
        matchResult.unmatchedStations.map { prices ->
            val ref = prices.station.toPlaceRef()
            SearchResult(
                place = ref,
                kind = PlaceKind.Fuel,
                fuelPrices = prices,
                osmDetails = OsmDetails.from(ref.facts),
            )
        }
    return if (unmatched.isEmpty()) enriched else enriched + unmatched
}

private fun orderCorridorResults(
    hits: List<AlongRoutePlace>,
    sortByCheapest: Boolean,
    grade: FuelGrade?,
): List<AlongRoutePlace> {
    val comparator =
        if (sortByCheapest && grade != null) {
            compareBy<AlongRoutePlace>(
                { it.fuelPrices?.bestPriceFor(grade)?.price ?: Double.POSITIVE_INFINITY },
                { detourMinutes(it.detourSeconds) ?: Int.MAX_VALUE },
                { if (it.detourSeconds != null) 0 else detourStep(it.detourMeters) },
                { it.alongMeters },
                { it.detourMeters },
            )
        } else {
            compareBy<AlongRoutePlace>(
                { detourMinutes(it.detourSeconds) ?: Int.MAX_VALUE },
                { if (it.detourSeconds != null) 0 else detourStep(it.detourMeters) },
                { it.alongMeters },
                { it.detourMeters },
            )
        }
    return hits.sortedWith(comparator)
}

/** Filters [candidates] to the corridor around [ahead] and orders by detour step then distance ahead. */
internal fun rankCorridorCandidates(
    candidates: List<SearchResult>,
    ahead: List<GeoPoint>,
): List<AlongRoutePlace> {
    val measured =
        candidates.mapNotNull { res ->
            val point = res.place.point ?: return@mapNotNull null
            val (perp, along) = distanceToPolylineMeters(point, ahead)
            AlongRoutePlace(res, detourMeters = perp, alongMeters = along)
        }
    val tight = measured.filter { it.detourMeters <= CORRIDOR_RADIUS_METERS }
    val pool = tight.ifEmpty { measured.filter { it.detourMeters <= MAX_CORRIDOR_RADIUS_METERS } }
    return pool.sortedWith(
        compareBy<AlongRoutePlace>(
            { detourStep(it.detourMeters) },
            { it.alongMeters },
            { it.detourMeters },
        ),
    )
}
