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
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.fuel.FUEL_FALLBACK_GRADES
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.FuelPriceEntry
import to.pubky.maps.fuel.FuelPriceLookup
import to.pubky.maps.fuel.FuelStationPrices
import to.pubky.maps.fuel.OsmFuelCandidate
import to.pubky.maps.fuel.availableFuelGrades
import to.pubky.maps.fuel.cheapestEuroPriceForSort
import to.pubky.maps.fuel.countryWidePricesAt
import to.pubky.maps.fuel.matchFuelStations
import to.pubky.maps.fuel.preferredFuelGradeForQuery
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.map.shortestLongitudeArc
import to.pubky.maps.offline.OfflinePlace
import to.pubky.maps.offline.OfflinePlaceSearch
import to.pubky.maps.place.ChargerStatusLookup
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OpeningLine
import to.pubky.maps.place.OpeningSchedule
import to.pubky.maps.place.OpeningStatus
import to.pubky.maps.place.OsmDetails
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.place.defaultPlaceClock
import to.pubky.maps.place.isFuelStation
import to.pubky.maps.place.title
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteProgress
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.cumulativeMeters
import to.pubky.maps.routing.distanceToSegmentMeters
import to.pubky.maps.routing.interpolateGeoPoint
import to.pubky.maps.routing.metersBetween
import to.pubky.maps.routing.shortestLonDelta
import to.pubky.maps.routing.wrapLongitude
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.unbrokenFact
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.roundToInt

/** Maximum distance ahead along the remaining route searched for along-route stops (30 km). */
internal const val CORRIDOR_LOOKAHEAD_METERS = 30_000.0

/** Maximum perpendicular distance from the route polyline for a candidate stop. */
internal const val CORRIDOR_RADIUS_METERS = 2_500.0

/** Fallback perpendicular distance when no match falls inside [CORRIDOR_RADIUS_METERS]. */
internal const val MAX_CORRIDOR_RADIUS_METERS = 5_000.0

/** Maximum perpendicular distance for a confirmed zero-detour stop to read `"On route"`. */
internal const val ON_ROUTE_MAX_DETOUR_METERS = 50.0

/** Maximum routing detour time (in seconds) for a stop to read `"On route"`. */
internal const val ON_ROUTE_MAX_DETOUR_SECONDS = 30.0

/** Distance strictly behind the remaining route start past which a candidate is ignored. */
internal const val BEHIND_START_TOLERANCE_METERS = 20.0

private const val CORRIDOR_SAMPLES = 10
internal const val MAX_ALONG_RESULTS = 8
internal const val MAX_DETOUR_CANDIDATES = 8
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
    Fuel("Fuel", "fuel", listOf(OsmTag("amenity", "fuel")), allowsUnnamed = true),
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
    /** Distance from the start of [AlongRouteState.searchedRoute] when searched, or null when unknown. */
    val routeAlongMeters: Double? = null,
) {
    /**
     * True only when this stop is past the route start, within [ON_ROUTE_MAX_DETOUR_METERS] of the
     * line, and confirmed by routing to add under [ON_ROUTE_MAX_DETOUR_SECONDS] (ruling out opposite
     * motorway carriageways and unconfirmed straight-line guesses).
     */
    val isOnRoute: Boolean
        get() =
            detourSeconds != null &&
                detourSeconds < ON_ROUTE_MAX_DETOUR_SECONDS &&
                detourMeters < ON_ROUTE_MAX_DETOUR_METERS &&
                alongMeters > 0.0
}

/** Current state of the along-route stop search opened during guidance. */
data class AlongRouteState(
    val open: Boolean = false,
    val query: String = "",
    val activeTile: AlongRouteTile? = null,
    val loading: Boolean = false,
    val computingDetours: Boolean = false,
    val results: List<AlongRoutePlace> = emptyList(),
    val selectedUri: String? = null,
    val searchId: Int = 0,
    val unreachable: Boolean = false,
    val hiddenTooShortCount: Int = 0,
    val sortByCheapest: Boolean = false,
    val availableFuelGrades: List<FuelGrade> = emptyList(),
    val activeFuelGrade: FuelGrade? = null,
    val overnightFilters: OvernightFilters = OvernightFilters(),
    val offersOvernightFilter: Boolean = false,
    /** With every online source down, the overnight filters whose tags the offline maps lack ([overnightFiltersWithoutFacts]). */
    val offlineOvernightWithoutFacts: Set<OvernightFilter> = emptySet(),
    val offersNoCampsitesFilter: Boolean = false,
    val eveningWindow: EveningWindow? = null,
    val nearEvening: Boolean = false,
    /** Route on which [results] were searched, so stop placement knows if a new route came since. */
    val searchedRoute: Route? = null,
    /** Whether this search was started on a planned route before Start (`!directions.guiding`). */
    val forPlannedRoute: Boolean = false,
) {
    /** True when the user has picked a category tile or submitted a query (results sheet active). */
    val showingResults: Boolean
        get() = open && (activeTile != null || query.isNotEmpty())

    /** Currently selected along-route station when [selectedUri] matches one of [results]. */
    val selectedPlace: AlongRoutePlace?
        get() = selectedUri?.let { uri -> results.firstOrNull { it.result.place.uri == uri } }
}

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
    val vehicleLengthMeters: () -> Double? = { null },
    val vehicleHeightMeters: () -> Double? = { null },
    val preferredFuel: () -> String? = { null },
    val clock: () -> PlaceClock = ::defaultPlaceClock,
    val zonesVersion: StateFlow<Int> = PlaceTimeZones.version,
    val ensureTimeZonesLoaded: suspend () -> Unit = { PlaceTimeZones.ensureLoaded(io) },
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
    /** Extra seconds via each place, measured from a point of the route (metres from its start) rather than from the driver. */
    private val detourSecondsFrom: (suspend (List<GeoPoint>, Double) -> List<Double?>)? = null,
) {
    private val _state = MutableStateFlow(AlongRouteState())
    val state: StateFlow<AlongRouteState> = _state.asStateFlow()

    private var job: Job? = null
    private var detourJob: Job? = null
    private var timeZoneLoadJob: Job? = null
    private var allCorridorHits: List<AlongRoutePlace> = emptyList()
    private var allFittingHits: List<AlongRoutePlace> = emptyList()
    private var allUnfilteredHits: List<AlongRoutePlace> = emptyList()
    private var activeCategory: SearchCategory? = null
    private var userPickedFuelGrade: Boolean = false
    private var resolvedPreferredFuel: String? = null
    private var nextSearchId = 0
    private val attemptedDetourUris = HashSet<String>()

    /** Where on the route detours are measured from while the search looks [AlongRouteState.nearEvening]; null = from the driver. */
    private var detourFromAlong: Double? = null

    private suspend fun detoursOf(points: List<GeoPoint>): List<Double?> {
        val from = detourFromAlong ?: return detourSeconds(points)
        return detourSecondsFrom?.invoke(points, from) ?: List(points.size) { null }
    }

    fun open() {
        job?.cancel()
        job = null
        detourJob?.cancel()
        detourJob = null
        timeZoneLoadJob?.cancel()
        timeZoneLoadJob = null
        attemptedDetourUris.clear()
        allCorridorHits = emptyList()
        allFittingHits = emptyList()
        allUnfilteredHits = emptyList()
        activeCategory = null
        userPickedFuelGrade = false
        resolvedPreferredFuel = null
        detourFromAlong = null
        _state.value = AlongRouteState(open = true)
    }

    fun close() {
        job?.cancel()
        job = null
        detourJob?.cancel()
        detourJob = null
        timeZoneLoadJob?.cancel()
        timeZoneLoadJob = null
        attemptedDetourUris.clear()
        allCorridorHits = emptyList()
        allFittingHits = emptyList()
        allUnfilteredHits = emptyList()
        activeCategory = null
        userPickedFuelGrade = false
        resolvedPreferredFuel = null
        detourFromAlong = null
        _state.value = AlongRouteState()
    }

    fun backToTiles() {
        job?.cancel()
        job = null
        detourJob?.cancel()
        detourJob = null
        timeZoneLoadJob?.cancel()
        timeZoneLoadJob = null
        attemptedDetourUris.clear()
        allCorridorHits = emptyList()
        allFittingHits = emptyList()
        allUnfilteredHits = emptyList()
        activeCategory = null
        userPickedFuelGrade = false
        resolvedPreferredFuel = null
        detourFromAlong = null
        _state.value = AlongRouteState(open = true)
    }

    /** Selects a station by [uri] for preview/confirmation, or clears selection when null. */
    fun selectPlace(uri: String?) {
        val current = _state.value
        if (!current.showingResults) return
        val resolved = uri?.takeIf { target -> current.results.any { it.result.place.uri == target } }
        if (resolved != current.selectedUri) {
            _state.value = current.copy(selectedUri = resolved)
        }
    }

    /** Re-evaluates active corridor results against the updated My vehicle length, height and fuel settings. */
    fun onVehicleChanged() {
        val current = _state.value
        if (!current.open || current.loading || allUnfilteredHits.isEmpty()) return
        val category = activeCategory
        val canFilterLength = category != null && category.hidesTooShortForVehicle()
        val currentPreferredFuel = sources.preferredFuel()
        val canUpdateFuel =
            current.availableFuelGrades.isNotEmpty() &&
                !userPickedFuelGrade &&
                currentPreferredFuel != resolvedPreferredFuel
        if (!canFilterLength && !canUpdateFuel) return

        val (tooShortCount, fitting) =
            if (canFilterLength) {
                val vehicle = VehicleSize.of(sources.vehicleLengthMeters(), sources.vehicleHeightMeters())
                val (tooShort, keep) =
                    if (vehicle != null) {
                        allUnfilteredHits.partition { it.result.tooSmallForVehicle(vehicle) }
                    } else {
                        emptyList<AlongRoutePlace>() to allUnfilteredHits
                    }
                tooShort.size to keep
            } else {
                current.hiddenTooShortCount to allFittingHits
            }
        val filtered = filterCorridorOvernight(fitting, current.overnightFilters, sources.clock())
        val nextGrade =
            if (canUpdateFuel) {
                resolvedPreferredFuel = currentPreferredFuel
                preferredFuelGradeForQuery(
                    query = current.query,
                    available = current.availableFuelGrades,
                    requiredFactKeys = category.fuelFactKeys(),
                    preferredFuel = currentPreferredFuel,
                )
            } else {
                current.activeFuelGrade
            }
        val nextCheapest = current.sortByCheapest && nextGrade != null
        val reordered = orderCorridorResults(filtered, nextCheapest, nextGrade).take(MAX_ALONG_RESULTS)
        if (reordered == current.results &&
            tooShortCount == current.hiddenTooShortCount &&
            nextGrade == current.activeFuelGrade &&
            nextCheapest == current.sortByCheapest
        ) {
            return
        }
        allFittingHits = fitting
        allCorridorHits = filtered
        val keptSelection = current.selectedUri?.takeIf { target -> reordered.any { it.result.place.uri == target } }
        _state.value =
            current.copy(
                sortByCheapest = nextCheapest,
                activeFuelGrade = nextGrade,
                results = reordered,
                selectedUri = keptSelection,
                hiddenTooShortCount = tooShortCount,
            )
        if (job?.isActive != true) refreshMissingDetours(reordered)
    }

    /** Toggles an overnight/motorhome/camping filter chip on the active corridor results. */
    fun toggleOvernightFilter(filter: OvernightFilter) {
        val current = _state.value
        if (!current.open || current.loading) return
        val nextFilters = current.overnightFilters.toggle(filter)
        val versionBefore = sources.zonesVersion.value
        val filtered = filterCorridorOvernight(allFittingHits, nextFilters, sources.clock())
        val reordered = orderCorridorResults(filtered, current.sortByCheapest, current.activeFuelGrade).take(MAX_ALONG_RESULTS)
        allCorridorHits = filtered
        val keptSelection = current.selectedUri?.takeIf { target -> reordered.any { it.result.place.uri == target } }
        _state.value =
            current.copy(
                overnightFilters = nextFilters,
                offersNoCampsitesFilter =
                    nextFilters.noCampsites || (current.offersOvernightFilter && activeCategory?.isCampsiteOnlyCategory() != true),
                results = reordered,
                selectedUri = keptSelection,
            )
        if (job?.isActive != true) refreshMissingDetours(reordered)
        if (nextFilters.openNow) {
            refreshOpenNowWhenTimeZonesLoad(versionBefore)
        }
    }

    private fun refreshOpenNowWhenTimeZonesLoad(versionAtTap: Int) {
        if (sources.zonesVersion.value != versionAtTap) {
            reFilterOpenNow()
            return
        }
        if (sources.zonesVersion.value > 0 || timeZoneLoadJob?.isActive == true) return
        val activeSearchId = _state.value.searchId
        timeZoneLoadJob =
            scope.launch {
                sources.ensureTimeZonesLoaded()
                val cur = _state.value
                if (!cur.open || cur.loading || !cur.overnightFilters.openNow || cur.searchId != activeSearchId ||
                    sources.zonesVersion.value == versionAtTap
                ) {
                    return@launch
                }
                reFilterOpenNow()
            }
    }

    private fun reFilterOpenNow() {
        val cur = _state.value
        if (!cur.open || cur.loading || !cur.overnightFilters.openNow) return
        val filtered = filterCorridorOvernight(allFittingHits, cur.overnightFilters, sources.clock())
        val reordered = orderCorridorResults(filtered, cur.sortByCheapest, cur.activeFuelGrade).take(MAX_ALONG_RESULTS)
        if (reordered == cur.results && filtered == allCorridorHits) return
        allCorridorHits = filtered
        val keptSelection = cur.selectedUri?.takeIf { target -> reordered.any { it.result.place.uri == target } }
        _state.value = cur.copy(results = reordered, selectedUri = keptSelection)
        if (job?.isActive != true) refreshMissingDetours(reordered)
    }

    /** Toggles sorting along-route fuel results by cheapest price for the active fuel grade. */
    fun toggleCheapestFuel() {
        val current = _state.value
        if (current.availableFuelGrades.isEmpty()) return
        val nextCheapest = !current.sortByCheapest
        val grade = current.activeFuelGrade ?: current.availableFuelGrades.first()
        val reordered = orderCorridorResults(allCorridorHits, nextCheapest, grade).take(MAX_ALONG_RESULTS)
        val keptSelection = current.selectedUri?.takeIf { target -> reordered.any { it.result.place.uri == target } }
        _state.value =
            current.copy(
                sortByCheapest = nextCheapest,
                activeFuelGrade = grade,
                results = reordered,
                selectedUri = keptSelection,
            )
        if (job?.isActive != true) refreshMissingDetours(reordered)
    }

    /** Selects which fuel grade to highlight and compare prices for along the route. */
    fun setFuelGrade(grade: FuelGrade) {
        val current = _state.value
        if (grade !in current.availableFuelGrades) return
        userPickedFuelGrade = true
        sources.fuelPrices?.rememberLastFuelGrade(grade)
        scope.launch { sources.fuelPrices?.saveLastFuelGrade(grade) }
        val reordered = orderCorridorResults(allCorridorHits, current.sortByCheapest, grade).take(MAX_ALONG_RESULTS)
        val keptSelection = current.selectedUri?.takeIf { target -> reordered.any { it.result.place.uri == target } }
        _state.value = current.copy(activeFuelGrade = grade, results = reordered, selectedUri = keptSelection)
        if (current.sortByCheapest && job?.isActive != true) refreshMissingDetours(reordered)
    }

    private fun refreshMissingDetours(shown: List<AlongRoutePlace>) {
        detourJob?.cancel()
        detourJob = null
        val needs =
            shown
                .take(MAX_DETOUR_CANDIDATES)
                .filter {
                    it.detourSeconds == null &&
                        it.result.place.point != null &&
                        it.result.place.uri !in attemptedDetourUris
                }
        if (needs.isEmpty()) return
        val activeSearchId = _state.value.searchId
        detourJob =
            scope.launch {
                val points = needs.mapNotNull { it.result.place.point }
                val extra =
                    try {
                        detoursOf(points)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        return@launch
                    }
                if (_state.value.searchId == activeSearchId) {
                    attemptedDetourUris += needs.map { it.result.place.uri }
                }
                val detourByUri =
                    needs
                        .mapIndexedNotNull { i, item ->
                            extra.getOrNull(i)?.let { item.result.place.uri to it }
                        }.toMap()
                if (detourByUri.isEmpty()) return@launch
                val cur = _state.value
                if (!cur.open || cur.searchId != activeSearchId || allCorridorHits.isEmpty()) return@launch
                allUnfilteredHits =
                    allUnfilteredHits.map { item ->
                        val sec = detourByUri[item.result.place.uri]
                        if (sec != null) item.copy(detourSeconds = sec) else item
                    }
                allFittingHits =
                    allFittingHits.map { item ->
                        val sec = detourByUri[item.result.place.uri]
                        if (sec != null) item.copy(detourSeconds = sec) else item
                    }
                allCorridorHits =
                    allCorridorHits.map { item ->
                        val sec = detourByUri[item.result.place.uri]
                        if (sec != null) item.copy(detourSeconds = sec) else item
                    }
                val updated = orderCorridorResults(allCorridorHits, cur.sortByCheapest, cur.activeFuelGrade).take(MAX_ALONG_RESULTS)
                val keptSelection = cur.selectedUri?.takeIf { target -> updated.any { it.result.place.uri == target } }
                _state.value = cur.copy(results = updated, selectedUri = keptSelection)
            }
    }

    fun pickTile(
        tile: AlongRouteTile,
        directions: Directions,
        preserveFuelFilter: Boolean = false,
        nearEvening: Boolean? = null,
    ) {
        runSearch(
            query = tile.label,
            tile = tile,
            directions = directions,
            preserveFuelFilter = preserveFuelFilter,
            nearEvening = nearEvening,
        )
    }

    /**
     * Moves the search to where the route is at 20:00 ([AlongRouteState.eveningWindow]) or back to
     * the road ahead of the driver, keeping the query and its filters.
     */
    fun toggleNearEvening(directions: Directions) {
        val current = _state.value
        if (!current.showingResults || current.loading) return
        if (!current.nearEvening) {
            if (current.eveningWindow == null) return
            val route = (directions.status as? RouteStatus.Found)?.route
            val progress = if (!directions.guiding) null else directions.realPositionAndProgress()?.second
            val clockNow = sources.clock()
            val liveEvening = eveningWindowFor(route, progress, directions.guiding, clockNow)
            if (liveEvening == null) {
                _state.value = current.copy(eveningWindow = null, nearEvening = false)
                return
            }
        }
        runSearch(
            query = current.query,
            tile = current.activeTile,
            directions = directions,
            preserveFuelFilter = true,
            nearEvening = !current.nearEvening,
        )
    }

    fun searchText(
        text: String,
        directions: Directions,
        preserveFuelFilter: Boolean = false,
    ) {
        val trimmed = text.trim()
        if (trimmed.isEmpty()) {
            backToTiles()
            return
        }
        runSearch(query = trimmed, tile = null, directions = directions, preserveFuelFilter = preserveFuelFilter)
    }

    private fun runSearch(
        query: String,
        tile: AlongRouteTile?,
        directions: Directions,
        preserveFuelFilter: Boolean = false,
        nearEvening: Boolean? = null,
    ) {
        val route = (directions.status as? RouteStatus.Found)?.route
        // Before guidance's first fix there is no progress yet: work it out once from the position,
        // so the corridor starts where the driver is on the road and not at the route's first point.
        // While planning before Start, search from the route's start (progress = null).
        val realOrigin = if (directions.guiding) directions.realPositionAndProgress() else null
        val position = if (directions.guiding) realOrigin?.first else directions.position
        val progress = if (!directions.guiding) null else realOrigin?.second
        val fallbackAhead =
            when {
                route == null -> listOfNotNull(position, directions.place)
                !directions.guiding -> routePointsAhead(route, progress = null, position = null)
                else -> routePointsAhead(route, progress, position)
            }
        if (fallbackAhead.isEmpty()) return
        val priorState = _state.value
        val sameSearch = priorState.open && priorState.activeTile == tile && priorState.query == query
        val preservedCheapest = preserveFuelFilter && sameSearch && priorState.sortByCheapest
        val keepUserGrade = preserveFuelFilter && sameSearch && userPickedFuelGrade
        val preservedGrade = if (keepUserGrade) priorState.activeFuelGrade else null
        val preservedCheapestGrade = if (preservedCheapest) priorState.activeFuelGrade else null
        val preservedOvernight = if (preserveFuelFilter && sameSearch) priorState.overnightFilters else OvernightFilters()
        userPickedFuelGrade = keepUserGrade
        val wantsEvening = nearEvening ?: (preserveFuelFilter && sameSearch && priorState.nearEvening)
        job?.cancel()
        detourJob?.cancel()
        detourJob = null
        timeZoneLoadJob?.cancel()
        timeZoneLoadJob = null
        attemptedDetourUris.clear()
        val searchId = ++nextSearchId
        _state.value =
            AlongRouteState(
                open = true,
                query = query,
                activeTile = tile,
                loading = true,
                computingDetours = false,
                results = emptyList(),
                selectedUri = null,
                searchId = searchId,
                unreachable = false,
                sortByCheapest = preservedCheapest,
                activeFuelGrade = preservedGrade ?: preservedCheapestGrade,
                overnightFilters = preservedOvernight,
                eveningWindow = priorState.eveningWindow.takeIf { sameSearch },
                nearEvening = wantsEvening,
                forPlannedRoute = !directions.guiding,
            )
        job =
            scope.launch {
                val category =
                    tile?.category() ?: run {
                        CategoryPresets.ensureLoaded(sources.io)
                        CountryLanguages.ensureLoaded(sources.io)
                        searchCategoryIfLoaded(
                            query,
                            sources.languagesFor(
                                SearchArea(fallbackAhead.first(), zoom = 13.0, halfDiagonalMeters = CORRIDOR_RADIUS_METERS),
                            ),
                        )
                    }
                if (tile == AlongRouteTile.Overnight ||
                    category?.isOvernightCategory() == true ||
                    preservedOvernight.openNow ||
                    wantsEvening
                ) {
                    sources.ensureTimeZonesLoaded()
                }
                val clockNow = sources.clock()
                val evening = eveningWindowFor(route, progress, directions.guiding, clockNow)
                if (nearEvening == true && evening == null && priorState.showingResults && !priorState.nearEvening) {
                    _state.value = priorState.copy(eveningWindow = null, nearEvening = false, computingDetours = false)
                    return@launch
                }
                val eveningPoints =
                    if (wantsEvening && route != null && evening != null) eveningWindowPoints(route, evening) else emptyList()
                val useEvening = eveningPoints.size >= 2
                val ahead = if (useEvening) eveningPoints else fallbackAhead
                val startHeading = if (useEvening) polylineStartHeading(ahead) else routeStartHeading(route, progress)
                // Rows of the evening's stretch show how far they are from the driver (or planned start), not from the stretch's start.
                val driverAlong = if (directions.guiding) (progress?.along ?: 0.0) else 0.0
                val alongOffset = if (useEvening && evening != null) evening.startAlong - driverAlong else 0.0
                val searchStartAlong =
                    when {
                        route == null || route.points.size < 2 -> {
                            null
                        }

                        useEvening && evening != null -> {
                            evening.startAlong
                        }

                        progress != null -> {
                            val seg = progress.segment.coerceIn(0, route.points.lastIndex - 1)
                            val routeAlong = cumulativeMeters(route.points)
                            val t =
                                if (position != null) {
                                    distanceToSegmentMeters(position, route.points[seg], route.points[seg + 1]).second
                                } else {
                                    0.0
                                }
                            routeAlong[seg] + t * (routeAlong[seg + 1] - routeAlong[seg])
                        }

                        else -> {
                            0.0
                        }
                    }
                detourFromAlong = if (useEvening) evening?.startAlong else null
                val bands = corridorBands(ahead)
                val centre = ahead.first()
                val bounds = corridorBounds(ahead, centre, CORRIDOR_RADIUS_METERS)
                val box = bounds.box
                val area =
                    SearchArea(
                        centre = centre,
                        zoom = 13.0,
                        halfDiagonalMeters = bounds.halfDiagonalMeters,
                        view = if (bounds.spansAntimeridian) null else box,
                    )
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
                            val pin = async { sources.placeSearch.pinakes(query, area, viewer, within = area.view) }
                            val off = async { sources.offline?.searchCategoryByRules(category, area) }
                            FetchedCorridor(
                                photon = null,
                                pinakes = pin.await(),
                                overpass = ovp.await(),
                                offline = off.await(),
                            )
                        } else {
                            val pho = async { sources.placeSearch.photon(query, area, within = area.view) }
                            val pin = async { sources.placeSearch.pinakes(query, area, viewer, within = area.view) }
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
                val mergedFactsByOsm = mergeFactsByOsm(kept.facts, offlineAll)
                // "Overnight" leaves out the car parks that do not say motorhomes may park there,
                // as well as refused campsites and Pinakes/Photon elements lacking required facts.
                val mergedOffline = if (category == null) offlineAll else offlineAll.admittedBy(category, mergedFactsByOsm)
                val mergedPhoton = if (category == null) photon else photon.photonAdmittedBy(category, mergedFactsByOsm)
                val mergedPinakes = if (category == null) pinakes else pinakes.pinakesAdmittedBy(category, mergedFactsByOsm)
                val merged =
                    SearchRanking.merge(
                        photon = mergedPhoton,
                        pinakes = mergedPinakes,
                        offline = mergedOffline,
                    )
                val withFacts = merged.map { it.withFacts(kept.facts, kept.hours, kept.askedPlugs) }
                val requiredFiltered =
                    if (category == null || category.requiredFacts.isEmpty()) {
                        withFacts
                    } else {
                        withFacts.filter { row ->
                            category.admitsRequiredFacts(row.place.facts) ||
                                (
                                    row.place.osm
                                        ?.let(mergedFactsByOsm::get)
                                        ?.let(category::admitsRequiredFacts) == true
                                )
                        }
                    }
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
                                rows = requiredFiltered,
                                index = chargerIndex,
                                viewBox = null,
                                appendUnmatched = false,
                            )
                        }
                    } else {
                        requiredFiltered
                    }
                val fuelAnswer = fuelTask?.await()
                val fuelCountries = fuelAnswer?.countries.orEmpty()
                val (availableGrades, rawHits) =
                    if (fuelCountries.isNotEmpty()) {
                        withContext(sources.io) {
                            val withFuel = attachCorridorFuelPrices(withLiveStatus, fuelCountries, ahead)
                            val grades = availableFuelGrades(withFuel.mapNotNull { it.fuelPrices })
                            grades to rankCorridorCandidates(withFuel, ahead, startHeading)
                        }
                    } else {
                        emptyList<FuelGrade>() to rankCorridorCandidates(withLiveStatus, ahead, startHeading)
                    }
                val unfilteredHits =
                    rawHits.map {
                        it.copy(
                            fuelPrices = it.result.fuelPrices,
                            alongMeters = it.alongMeters + alongOffset,
                            routeAlongMeters = searchStartAlong?.plus(it.alongMeters),
                        )
                    }
                val currentPreferredFuel = sources.preferredFuel()
                resolvedPreferredFuel = currentPreferredFuel
                val activeGrade =
                    if (availableGrades.isNotEmpty()) {
                        val defaultGrade =
                            preferredFuelGradeForQuery(
                                query = query,
                                available = availableGrades,
                                requiredFactKeys = category.fuelFactKeys(),
                                preferredFuel = currentPreferredFuel,
                            )
                        preservedGrade?.takeIf { it in availableGrades }
                            ?: defaultGrade
                            ?: if (preservedCheapest) {
                                preservedCheapestGrade?.takeIf { it in availableGrades } ?: availableGrades.first()
                            } else {
                                null
                            }
                    } else {
                        null
                    }
                activeCategory = category
                userPickedFuelGrade = keepUserGrade && preservedGrade != null && preservedGrade == activeGrade
                allUnfilteredHits = unfilteredHits
                val vehicle = VehicleSize.of(sources.vehicleLengthMeters(), sources.vehicleHeightMeters())
                val (tooShortHits, fittingHits) =
                    if (vehicle != null && category?.hidesTooShortForVehicle() == true) {
                        unfilteredHits.partition { it.result.tooSmallForVehicle(vehicle) }
                    } else {
                        emptyList<AlongRoutePlace>() to unfilteredHits
                    }
                allFittingHits = fittingHits
                val corridorHits = filterCorridorOvernight(fittingHits, preservedOvernight, sources.clock())
                allCorridorHits = corridorHits
                val queriedOnline = listOfNotNull(fetched.photon, fetched.pinakes, fetched.overpass)
                val allOnlineDown = queriedOnline.isNotEmpty() && queriedOnline.all { it is SourceAnswer.Unreachable }
                val keepCheapest = preservedCheapest && activeGrade != null
                val initialTop = orderCorridorResults(corridorHits, keepCheapest, activeGrade).take(MAX_ALONG_RESULTS)
                val offersOvernight =
                    useEvening ||
                        preservedOvernight.active ||
                        tile == AlongRouteTile.Overnight ||
                        (tile == null && category?.isOvernightCategory() == true) ||
                        (tile == null && category == null && initialTop.isNotEmpty() && initialTop.all { it.result.isOvernightSiteKind })
                val offersNoCampsites =
                    preservedOvernight.noCampsites || (offersOvernight && category?.isCampsiteOnlyCategory() != true)
                val needsDetours = initialTop.take(MAX_DETOUR_CANDIDATES).filter { it.result.place.point != null }
                val offlineOvernightWithoutFacts =
                    if (offersOvernight && allOnlineDown && fetched.offline != null) {
                        sources.offline?.overnightFiltersWithoutFacts(area).orEmpty()
                    } else {
                        emptySet()
                    }
                _state.value =
                    AlongRouteState(
                        open = true,
                        query = query,
                        activeTile = tile,
                        loading = false,
                        computingDetours = needsDetours.isNotEmpty(),
                        results = initialTop,
                        selectedUri = null,
                        searchId = searchId,
                        unreachable = unfilteredHits.isEmpty() && allOnlineDown && fetched.offline.isNullOrEmpty(),
                        hiddenTooShortCount = tooShortHits.size,
                        sortByCheapest = keepCheapest,
                        availableFuelGrades = availableGrades,
                        activeFuelGrade = activeGrade,
                        overnightFilters = preservedOvernight,
                        offersOvernightFilter = offersOvernight,
                        offlineOvernightWithoutFacts = offlineOvernightWithoutFacts,
                        offersNoCampsitesFilter = offersNoCampsites,
                        eveningWindow = evening,
                        nearEvening = useEvening,
                        searchedRoute = route,
                        forPlannedRoute = !directions.guiding,
                    )
                if (needsDetours.isEmpty()) return@launch
                val candidatePoints = needsDetours.mapNotNull { it.result.place.point }
                val extraSeconds =
                    try {
                        detoursOf(candidatePoints)
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        null
                    }
                if (extraSeconds != null && _state.value.searchId == searchId) {
                    attemptedDetourUris += needsDetours.map { it.result.place.uri }
                }
                val detourByUri =
                    if (extraSeconds == null) {
                        emptyMap()
                    } else {
                        needsDetours
                            .mapIndexedNotNull { index, place ->
                                extraSeconds.getOrNull(index)?.let { place.result.place.uri to it }
                            }.toMap()
                    }
                allUnfilteredHits =
                    allUnfilteredHits.map { place ->
                        val sec = detourByUri[place.result.place.uri]
                        if (sec != null) place.copy(detourSeconds = sec) else place
                    }
                allFittingHits =
                    allFittingHits.map { place ->
                        val sec = detourByUri[place.result.place.uri]
                        if (sec != null) place.copy(detourSeconds = sec) else place
                    }
                allCorridorHits =
                    allCorridorHits.map { place ->
                        val sec = detourByUri[place.result.place.uri]
                        if (sec != null) place.copy(detourSeconds = sec) else place
                    }
                val cur = _state.value
                val updated = orderCorridorResults(allCorridorHits, cur.sortByCheapest, cur.activeFuelGrade).take(MAX_ALONG_RESULTS)
                val keptSelection = cur.selectedUri?.takeIf { target -> updated.any { it.result.place.uri == target } }
                _state.value =
                    cur.copy(
                        computingDetours = false,
                        results = updated,
                        selectedUri = keptSelection,
                    )
                if (
                    cur.sortByCheapest != keepCheapest ||
                    (cur.sortByCheapest && cur.activeFuelGrade != activeGrade) ||
                    cur.overnightFilters != preservedOvernight
                ) {
                    refreshMissingDetours(updated)
                }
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

/** The way [points] go from their first point: its first stretch of line with a length, or null. */
internal fun polylineStartHeading(points: List<GeoPoint>): Pair<GeoPoint, GeoPoint>? {
    val first = points.firstOrNull() ?: return null
    val next = points.drop(1).firstOrNull { metersBetween(first, it) > 0.0 } ?: return null
    return first to next
}

/**
 * Direction of travel along the active route segment of [route] for [progress], or null when
 * [progress] is unavailable or [route] has fewer than two points.
 */
internal fun routeStartHeading(
    route: Route?,
    progress: RouteProgress?,
): Pair<GeoPoint, GeoPoint>? {
    val pts = route?.points ?: return null
    if (progress == null || pts.size < 2) return null
    val seg = progress.segment.coerceIn(0, pts.lastIndex - 1)
    val a = pts[seg]
    val b = pts[seg + 1]
    if (metersBetween(a, b) > 0.0) return a to b
    val next = pts.drop(seg + 1).firstOrNull { metersBetween(a, it) > 0.0 }
    if (next != null) return a to next
    val prev = pts.take(seg).lastOrNull { metersBetween(it, a) > 0.0 } ?: return null
    return prev to a
}

/**
 * Extracts the remaining points of [route] ahead of [progress] / [position] up to [maxMeters],
 * starting from [position] projected onto the active [progress] segment when available and keeping
 * at least two points when available.
 */
internal fun routePointsAhead(
    route: Route,
    progress: RouteProgress?,
    position: GeoPoint? = null,
    maxMeters: Double = CORRIDOR_LOOKAHEAD_METERS,
): List<GeoPoint> {
    val pts = route.points
    if (pts.isEmpty()) return emptyList()
    val out = ArrayList<GeoPoint>()
    val nextIndex =
        if (progress != null && pts.size >= 2) {
            val seg = progress.segment.coerceIn(0, pts.lastIndex - 1)
            val segStart = pts[seg]
            val segEnd = pts[seg + 1]
            val start =
                if (position != null) {
                    interpolateGeoPoint(segStart, segEnd, distanceToSegmentMeters(position, segStart, segEnd).second)
                } else {
                    segStart
                }
            out += start
            if (start == segEnd && seg + 1 < pts.lastIndex) seg + 2 else seg + 1
        } else {
            out += position ?: pts[0]
            1
        }
    var acc = 0.0
    for (i in nextIndex..pts.lastIndex) {
        val prev = out.last()
        val next = pts[i]
        val seg = metersBetween(prev, next)
        if (acc + seg > maxMeters && out.size >= 1) {
            out += interpolateGeoPoint(prev, next, (maxMeters - acc) / seg)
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
        out += interpolateGeoPoint(points[seg], points[seg + 1], t)
    }
    out += points.last()
    return out
}

private data class CorridorBounds(
    val box: GeoBox,
    val spansAntimeridian: Boolean,
    val halfDiagonalMeters: Double,
)

private fun corridorBounds(
    points: List<GeoPoint>,
    centre: GeoPoint,
    bufferMeters: Double = CORRIDOR_RADIUS_METERS,
): CorridorBounds {
    val minLat = points.minOf { it.lat }
    val maxLat = points.maxOf { it.lat }
    val midLat = (minLat + maxLat) / 2.0
    val dLat = bufferMeters / METERS_PER_DEGREE_LAT
    val cosLat = cos(midLat * PI / 180.0).coerceAtLeast(0.2)
    val dLon = bufferMeters / (METERS_PER_DEGREE_LAT * cosLat)
    val south = (minLat - dLat).coerceAtLeast(-89.9)
    val north = (maxLat + dLat).coerceAtMost(89.9)
    val (arcWest, arcEast) = shortestLongitudeArc(points)
    val rawWest = arcWest - dLon
    val rawEast = arcEast + dLon
    val spansAntimeridian = rawWest < -180.0 || rawEast > 180.0
    val box =
        if (spansAntimeridian) {
            GeoBox(west = -180.0, south = south, east = 180.0, north = north)
        } else {
            GeoBox(west = rawWest, south = south, east = rawEast, north = north)
        }
    val halfDiag =
        if (rawEast - rawWest < 180.0) {
            val westLon = wrapLongitude(rawWest)
            val eastLon = wrapLongitude(rawEast)
            maxOf(
                distanceMeters(centre, GeoPoint(south, westLon)),
                distanceMeters(centre, GeoPoint(south, eastLon)),
                distanceMeters(centre, GeoPoint(north, westLon)),
                distanceMeters(centre, GeoPoint(north, eastLon)),
                bufferMeters,
            )
        } else {
            maxOf(points.maxOf { distanceMeters(centre, it) } + bufferMeters, bufferMeters)
        }
    return CorridorBounds(box = box, spansAntimeridian = spansAntimeridian, halfDiagonalMeters = halfDiag)
}

/** Bounding box enclosing [points] expanded by [bufferMeters] on every side. */
internal fun corridorBox(
    points: List<GeoPoint>,
    bufferMeters: Double = CORRIDOR_RADIUS_METERS,
): GeoBox = corridorBounds(points, points.first(), bufferMeters).box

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

internal fun slicePolyline(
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

internal fun pointAtDistance(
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
    return interpolateGeoPoint(points[i], points[i + 1], t)
}

/** Groups perpendicular detours into steps where places within [DETOUR_STEP_METERS] rank equally. */
internal fun detourStep(detourMeters: Double): Int =
    if (detourMeters <= DETOUR_STEP_METERS) 0 else ((detourMeters - 1e-6) / DETOUR_STEP_METERS).toInt()

private fun filterCorridorOvernight(
    hits: List<AlongRoutePlace>,
    filters: OvernightFilters,
    clock: PlaceClock,
): List<AlongRoutePlace> = if (!filters.active) hits else hits.filter { it.result.matchesOvernightFilter(filters, clock) }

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
    val hasCountryWide = countries.values.any { it.hasCountryWidePrices }
    val enriched =
        rows.map { row ->
            val matched = matchResult.matchedByOsmKey[row.place.uri]
            if (matched != null) {
                row.copy(fuelPrices = matched)
            } else if (hasCountryWide && row.isFuelStation) {
                countryWidePricesAt(
                    countries = countries,
                    point = row.place.point,
                    name = row.place.name,
                    brand = row.place.facts["brand"],
                    address = row.place.address,
                    facts = row.place.facts,
                    operator = row.place.facts["operator"] ?: row.osmDetails?.operator,
                )?.let { row.copy(fuelPrices = it) } ?: row
            } else {
                row
            }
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
                { it.fuelPrices.cheapestEuroPriceForSort(grade) },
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

/** Best single fuel price entry to display for [item] given the user's [preferredGrade]. */
internal fun alongRouteFuelEntry(
    item: AlongRoutePlace,
    preferredGrade: FuelGrade?,
): FuelPriceEntry? {
    val prices = item.fuelPrices ?: item.result.fuelPrices ?: return null
    return preferredGrade?.let { prices.bestPriceFor(it) }
        ?: FUEL_FALLBACK_GRADES.firstNotNullOfOrNull { prices.bestPriceFor(it) }
        ?: prices.orderedPrices().firstOrNull()
}

/** Single-value detour duration badge (`"+2 min"`), always >= 1 min when detour time is shown. */
internal fun alongRouteDetourMinutesText(detourSeconds: Double?): String? =
    detourSeconds?.let { "+${(it / 60.0).roundToInt().coerceAtLeast(1)} min" }

/**
 * Single value shown inside a station's map pin: fresh fuel price for [preferredGrade] when known
 * (`"€1.679"`, never falling back to another grade or a stale price), else `"On route"` / `"+2 min"`
 * once routing detour time is known, else null (icon-only pin).
 */
internal fun alongRoutePinLabel(
    item: AlongRoutePlace,
    preferredGrade: FuelGrade?,
    nowEpochSec: Long? = null,
): String? {
    val prices = item.fuelPrices ?: item.result.fuelPrices
    val fuel =
        if (prices != null && preferredGrade != null && !prices.isCountryWide) {
            if (nowEpochSec != null) prices.freshPriceFor(preferredGrade, nowEpochSec) else prices.bestPriceFor(preferredGrade)
        } else {
            null
        }
    if (fuel != null) return fuel.formattedPrice(includeLiterUnit = false)
    return when {
        item.isOnRoute -> "On route"
        item.detourSeconds != null -> alongRouteDetourMinutesText(item.detourSeconds)
        else -> null
    }
}

private fun SearchCategory?.fuelFactKeys(): Set<String> =
    if (this == null) {
        emptySet()
    } else {
        requiredFacts.keys + tags.map { "${it.key}=${it.value}" }
    }

/** Supporting distance/time line for an along-route stop (`"+2 min · 1.3 km"` or `"On route · 800 m"`). */
internal fun alongRouteDetourLabel(
    item: AlongRoutePlace,
    unit: DistanceUnit,
): String {
    if (item.alongMeters < 10.0) {
        val minText = alongRouteDetourMinutesText(item.detourSeconds)?.let(::unbrokenFact)
        return when {
            item.isOnRoute -> "On route"
            minText != null -> minText
            item.detourMeters >= ON_ROUTE_MAX_DETOUR_METERS -> "${unbrokenFact(formatDistance(item.detourMeters, unit))} off route"
            else -> "Nearby"
        }
    }
    val ahead = unbrokenFact(formatDistance(item.alongMeters, unit))
    return when {
        item.isOnRoute -> {
            factsLine("On route", ahead)
        }

        item.detourSeconds != null -> {
            factsLine(alongRouteDetourMinutesText(item.detourSeconds)?.let(::unbrokenFact), ahead)
        }

        item.detourMeters >= ON_ROUTE_MAX_DETOUR_METERS -> {
            factsLine(ahead, "${unbrokenFact(formatDistance(item.detourMeters, unit))} off route")
        }

        else -> {
            ahead
        }
    }
}

/** Readable name for an along-route stop, falling back to brand, operator, or category when unnamed. */
internal fun alongRoutePlaceTitle(result: SearchResult): String {
    val place = result.place
    return place.name?.takeIf { it.isNotBlank() }?.let { place.title }
        ?: place.facts["brand"]?.takeIf { it.isNotBlank() }
        ?: place.facts["operator"]?.takeIf { it.isNotBlank() }
        ?: place.category?.takeIf { it.isNotBlank() }
        ?: result.kind.alongRouteFallbackLabel()
}

/** Opening status shown on along-route rows only when it matters (`"Closed"` or `"Open 24 hours"`). */
internal fun alongRouteImportantOpeningText(
    openingHours: String?,
    now: PlaceClock?,
    point: GeoPoint?,
): OpeningLine? {
    val schedule = openingHours?.let(OpeningSchedule::parse) ?: return null
    val local = now?.at(point) ?: return null
    return when (val status = schedule.status(local)) {
        is OpeningStatus.Closed -> OpeningLine(open = false, text = "Closed")
        is OpeningStatus.Open -> if (status.closesAt == null) OpeningLine(open = true, text = "Open 24 hours") else null
        OpeningStatus.Unknown -> null
    }
}

/**
 * True when [point] sits strictly behind the start of [polyline] (more than
 * [BEHIND_START_TOLERANCE_METERS] opposite [startHeading], or opposite the first two points of
 * [polyline] when [startHeading] is null) and is not closer to any forward stretch along [polyline].
 */
internal fun isBehindPolylineStart(
    point: GeoPoint,
    polyline: List<GeoPoint>,
    alongMeters: Double = distanceToPolylineMeters(point, polyline).second,
    startHeading: Pair<GeoPoint, GeoPoint>? = null,
): Boolean {
    if (polyline.size < 2) return false
    if (alongMeters > 0.0) return false
    val origin = polyline.first()
    val (dirStart, dirEnd) =
        if (startHeading != null) {
            startHeading
        } else {
            val next = polyline.drop(1).firstOrNull { metersBetween(origin, it) >= 1.0 } ?: return false
            origin to next
        }
    val scaleLon = cos(origin.lat * PI / 180.0) * METERS_PER_DEGREE_LAT
    val dxDir = shortestLonDelta(dirStart.lon, dirEnd.lon) * scaleLon
    val dyDir = (dirEnd.lat - dirStart.lat) * METERS_PER_DEGREE_LAT
    val dirLen = hypot(dxDir, dyDir)
    if (dirLen <= 0.0) return false
    val dxPt = shortestLonDelta(origin.lon, point.lon) * scaleLon
    val dyPt = (point.lat - origin.lat) * METERS_PER_DEGREE_LAT
    val forwardMeters = (dxPt * dxDir + dyPt * dyDir) / dirLen
    return forwardMeters < -BEHIND_START_TOLERANCE_METERS
}

/** Filters [candidates] to the corridor ahead around [ahead] and orders by detour step then distance ahead. */
internal fun rankCorridorCandidates(
    candidates: List<SearchResult>,
    ahead: List<GeoPoint>,
    startHeading: Pair<GeoPoint, GeoPoint>? = null,
): List<AlongRoutePlace> {
    val measured =
        candidates.mapNotNull { res ->
            val point = res.place.point ?: return@mapNotNull null
            val (perp, along) = distanceToPolylineMeters(point, ahead)
            if (isBehindPolylineStart(point, ahead, along, startHeading)) return@mapNotNull null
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
