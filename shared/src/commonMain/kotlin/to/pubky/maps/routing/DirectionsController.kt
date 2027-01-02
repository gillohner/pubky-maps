package to.pubky.maps.routing

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import org.maplibre.spatialk.geojson.BoundingBox
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.OsmId
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.search.CORRIDOR_LOOKAHEAD_METERS
import to.pubky.maps.search.MAX_CORRIDOR_RADIUS_METERS
import to.pubky.maps.search.VehicleSize
import to.pubky.maps.search.distanceToPolylineMeters
import to.pubky.maps.search.pointAtDistance
import to.pubky.maps.status.ServiceHealth
import to.pubky.maps.status.ServicePart
import to.pubky.maps.tracks.OpenTrack
import kotlin.math.abs
import kotlin.time.Clock
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
import kotlin.time.TimeMark
import kotlin.time.TimeSource

private const val MAX_LIVE_TRIP_LEGS = 4
private const val MAX_AVOID_BASELINE_CACHE_ENTRIES = 16
private const val MAX_TOLL_GEO_CACHE_ENTRIES = 16
private val TRANSIT_STALE_FIX_AGE = 45.seconds
private val MAX_FIX_AGE = 5.seconds

/**
 * How many positions in a row off the route ask for a new route: one fix that jumped (a reflection
 * between houses) is not taken for a wrong turn, two are, a second or two after it.
 */
internal const val REROUTE_AFTER_FIXES = 2

/**
 * How long after a new route was asked for while guiding the next one is asked by itself: well within
 * FOSSGIS' one request a second, and a driver who keeps off the new route too gets another within it.
 */
internal val REROUTE_SPACING = 10.seconds

/** Why directions have no position of the user to start (or end) at: each says it and offers its own way back. */
enum class NoLocationReason {
    /** Location access is off for good: only the app's system settings turn it on. */
    AccessOff,

    /**
     * Location access is not granted but may still be asked for: refused or dismissed in the system's
     * dialog, or not answered yet; asking again shows the dialog.
     */
    AccessNotAllowed,

    /** The phone's location is off (location tracking stopped); its location setting turns it on. */
    LocationOff,

    /** Only approximate location is allowed; saved routes need a precise position. */
    Approximate,

    /** Access is granted and the phone's location on, but no position came in time (indoors). */
    NoFix,
}

/** Where a route to a place stands. */
sealed interface RouteStatus {
    /** Waiting for the user's position (the permission dialog, the first fix). */
    data object Locating : RouteStatus

    /** The user's position is not there, for [reason]; one that comes later still starts the route. */
    data class NoLocation(
        val reason: NoLocationReason,
    ) : RouteStatus

    /** Asking the routing servers. */
    data object Finding : RouteStatus

    /** [server] found [route] for [askedPoints], with all usable options in [routes] ([selectedIndex] picked). */
    data class Found(
        val route: Route,
        val server: String,
        val askedPoints: List<GeoPoint> = emptyList(),
        val routes: List<Route> = listOf(route),
        val selectedIndex: Int = 0,
        val alternativeOptions: List<AlternativeRouteOption> = emptyList(),
        val askedWaypoints: List<RouteWaypoint> = askedPoints.map { RouteWaypoint(it) },
    ) : RouteStatus

    /** Public transport planner found [plan]; [selectedIndex] is drawn on the map. */
    data class TransitFound(
        val plan: TransitPlan,
        val selectedIndex: Int = 0,
        val loadingEarlier: Boolean = false,
        val loadingLater: Boolean = false,
        val pagingError: Boolean = false,
        val tripPageOpen: Boolean = false,
        val tripRun: TransitRunState? = null,
    ) : RouteStatus {
        val selectedTrip: TransitItinerary? get() = plan.itineraries.getOrNull(selectedIndex)
    }

    data class NoRoute(
        val reason: NoRouteReason,
    ) : RouteStatus

    /** No routing server answered. */
    data object Unreachable : RouteStatus
}

/** How many intermediate stops a route may hold between its start and its destination. */
const val MAX_ROUTE_STOPS = 8

/** How many dragged `through` shaping points a road route may hold apart from [MAX_ROUTE_STOPS]. */
const val MAX_ROUTE_THROUGH_POINTS = 5

/** Minimum intermediate stops before **Best order** optimization is offered. */
const val MIN_STOPS_TO_OPTIMIZE = 3

/** Whether two route waypoints refer to the same place. */
internal fun sameRoutePlace(
    uriA: String,
    pointA: GeoPoint,
    osmA: OsmId?,
    uriB: String,
    pointB: GeoPoint?,
    osmB: OsmId?,
): Boolean =
    when {
        uriA == uriB -> true
        osmA != null && osmB != null -> osmA == osmB
        else -> pointB != null && abs(pointB.lat - pointA.lat) < SAME_ROUTE_POINT && abs(pointB.lon - pointA.lon) < SAME_ROUTE_POINT
    }

/** About 5 m of latitude, less of longitude: two points of one place. */
private const val SAME_ROUTE_POINT = 0.00005

/** State of loading or showing the full vehicle run for one transit leg. */
sealed interface TransitRunState {
    val leg: TransitLeg
    val tripId: String

    data class Loading(
        override val leg: TransitLeg,
        override val tripId: String,
    ) : TransitRunState

    data class Found(
        override val leg: TransitLeg,
        override val tripId: String,
        val run: TransitTripRun,
    ) : TransitRunState

    data class Failed(
        override val leg: TransitLeg,
        override val tripId: String,
        val notFound: Boolean = false,
    ) : TransitRunState
}

/** Target on the map requested by tapping a stop or leg inside a transit trip page or full run. */
sealed interface TransitMapFocus {
    val tapCount: Int

    data class Stop(
        val point: GeoPoint,
        val name: String,
        override val tapCount: Int,
    ) : TransitMapFocus

    data class Leg(
        val bounds: BoundingBox,
        val fallbackPoint: GeoPoint?,
        override val tapCount: Int,
    ) : TransitMapFocus
}

/**
 * A place the user chose to start directions from ("Start here" on its page, as CoMaps' "Route from"
 * and OsmAnd's "Directions from"): the place [placeUri] at [point], named [name] in the route panel,
 * the OpenStreetMap element [osm] when its page knew one.
 */
data class RouteStart(
    val placeUri: String,
    val point: GeoPoint,
    val name: String,
    val osm: OsmId? = null,
) {
    /**
     * Whether the place [uri] at [point], the OpenStreetMap element [osm] when known, is this start:
     * the same link; else, when both know their element, the same element (two shops side by side
     * are two places, one place is one wherever a source puts its point); else, when either has no
     * element (a dropped pin, a link's text), the same point within about 5 m.
     */
    fun isPlace(
        uri: String,
        point: GeoPoint?,
        osm: OsmId? = null,
    ): Boolean = sameRoutePlace(placeUri, this.point, this.osm, uri, point, osm)
}

/** An intermediate stop on a planned route ([Directions.stops]), in route order between start and destination. */
data class RouteStop(
    val placeUri: String,
    val point: GeoPoint,
    val name: String,
    val osm: OsmId? = null,
)

/** A shaping point on a road route ([Directions.throughPoints]), dragged on the line or added via Place page (`type: "through"`). */
data class RouteThroughPoint(
    val point: GeoPoint,
    val legIndex: Int = 0,
)

/** Snapshot captured before a `through`-point edit so Undo restores the prior route cleanly. */
data class RouteThroughSnapshot(
    val opening: Int,
    val mode: TravelMode,
    val reversed: Boolean,
    val from: RouteStart?,
    val stops: List<RouteStop>,
    val previousDirections: Directions,
)

/** Outcome of adding, moving, or removing a `through` point while an existing road route is open. */
sealed interface RouteDragEditOutcome {
    data class Applied(
        val snapshot: RouteThroughSnapshot,
    ) : RouteDragEditOutcome

    data class KeptPrevious(
        val message: String,
    ) : RouteDragEditOutcome
}

/** One-shot spoken confirmation during guidance (e.g. adding or skipping a stop). */
data class GuidanceAnnouncement(
    val id: Int,
    val text: String,
)

/** A real position the phone measured, [accuracyMeters] wide when known, measured [age] ago. */
data class MeasuredFix(
    val point: GeoPoint,
    val accuracyMeters: Double?,
    val age: Duration,
)

/**
 * Directions between the place [placeUri] at [place] and the user's [position] once known, or the
 * place the user chose to start from ([from]), by [mode]: from the start to the place, or from the
 * place back to the start when [reversed] (the user swapped start and destination); [shownStep] the
 * step of the route's list the user tapped to see on the map.
 */
data class Directions(
    val placeUri: String,
    val place: GeoPoint,
    val mode: TravelMode,
    val position: GeoPoint?,
    val status: RouteStatus,
    /** The route starts at the place and ends at the user's position (at [from]). */
    val reversed: Boolean = false,
    /** The place the user chose to start from instead of their position; null for their position. */
    val from: RouteStart? = null,
    /** Intermediate stops between the route's first end and its last end, in the current direction. */
    val stops: List<RouteStop> = emptyList(),
    /**
     * How many leading [stops] have already been reached along the current route: skipped on a
     * reroute or a new mode/retry after End, and dropped from [stops] together with the new route.
     */
    val reachedStops: Int = 0,
    /** Intermediate `through` shaping points along road legs (`0..stops.size`), apart from [stops]. */
    val throughPoints: List<RouteThroughPoint> = emptyList(),
    /** How many leading [throughPoints] have already been passed during guidance. */
    val passedThrough: Int = 0,
    /** Invisible `through` shaping points used to bypass blocked low emission zones (`0..stops.size`). */
    val bypassPoints: List<RouteThroughPoint> = emptyList(),
    /** How many leading [bypassPoints] have already been passed during guidance. */
    val passedBypass: Int = 0,
    /** Automatic or offered detour metadata when a Car route avoids a blocked low emission zone. */
    val emissionBypass: RouteEmissionBypass? = null,
    /** True when the user explicitly tapped **Use the direct route** over an offered or taken LEZ bypass. */
    val userChoseDirect: Boolean = false,
    /**
     * Which opening of directions these are ([DirectionsController.start] counts them): the same for
     * the directions' other modes and way round, another once they are started again.
     */
    val opening: Int = 0,
    /**
     * The map has fitted the found route ([DirectionsController.routeFitted]), or brought the ends of
     * one that did not come into view ([DirectionsController.endsFitted]); false again for each new request.
     */
    val routeFitted: Boolean = false,
    /** The index in the found route's steps of the one the user tapped; null for none. */
    val shownStep: Int? = null,
    /** Counts the taps on steps ([DirectionsController.showStep]); the same step tapped again counts again. */
    val stepTaps: Int = 0,
    /** The tap the map has moved for ([DirectionsController.mapMovedToStep]). */
    val mapMovedForTap: Int = 0,
    /** The route guides the user from their position ([DirectionsController.startGuidance]) until they end it. */
    val guiding: Boolean = false,
    /** Where the user is on the route while it guides them, from their last position; null before one is known on this route. */
    val progress: RouteProgress? = null,
    /** Where the user is along a followed public transport trip ([TravelMode.Transit]); null outside transit guidance. */
    val transitProgress: TransitProgress? = null,
    /** Destination of the followed transit trip (fixed at guidance start so reversed routes keep their target). */
    val transitDestination: GeoPoint? = null,
    /**
     * When this guidance first found the user at the route's end ([RouteProgress.arrived]); kept until
     * it ends, also through a new route and positions past the end again. Null before.
     */
    val arrivedAt: Instant? = null,
    /**
     * While the route guides the user: a new route from where they are is asked for
     * ([DirectionsController.guide]); this one stays on the map and guides them until it comes.
     */
    val rerouting: Boolean = false,
    /**
     * While the route guides the user: why the last new route asked for did not come
     * ([RouteStatus.NoRoute], [RouteStatus.Unreachable]); this one still guides them.
     */
    val noNewRoute: RouteStatus? = null,
    /** The place's OpenStreetMap element when its page knew one, to tell it from a chosen start beside it. */
    val placeOsm: OsmId? = null,
    /**
     * Which request for a route these directions show ([DirectionsController] counts them): another
     * for each Try again, mode, swap or position that asks, even one answered within the same tap.
     */
    val request: Int = 0,
    /** Depart at / Arrive by choice for [TravelMode.Transit]. */
    val transitTime: TransitTimeChoice = TransitTimeChoice(),
    /** [TransitItinerary.id] most recently fitted into the map view. */
    val fittedTransitId: String? = null,
    /** Stop or leg tapped in the transit trip page or full run for the map to show. */
    val transitFocus: TransitMapFocus? = null,
    /** [TransitMapFocus.tapCount] that the map has already moved for. */
    val transitFocusMovedForTap: Int = 0,
    /** Spoken notice for the latest guided stop edit ([DirectionsController.addNextStop], [skipNextStop], [removeGuidedStop]). */
    val announcement: GuidanceAnnouncement? = null,
    /** Error notice shown on screen when a guided stop edit could not be routed, keeping the current route intact. */
    val stopNotice: GuidanceAnnouncement? = null,
    /** Vehicle sizes and road avoid options active for this Car route; null when default or non-Car. */
    val vehicle: VehicleProfile? = null,
    /** Whether `/trace_attributes` for this found Car route is still in flight (hides the toll line until settled). */
    val tollsPending: Boolean = false,
    /** ISO 3166-1 alpha-2 country codes with at least 0.5 km traced on this Car route. */
    val routeCountries: Set<String> = emptySet(),
    /** Qualified ISO 3166-1 alpha-2 country codes where this Car route uses tolled edges. */
    val tolledCountries: Set<String> = emptySet(),
    /** Indices of [steps] carrying `"Toll"`, or null when `/trace_attributes` has not resolved them. */
    val nonVignetteTollSteps: Set<Int>? = null,
    /** Travel time in seconds of the matching un-avoided Car route when known, for [routeAvoidCostLine]. */
    val avoidBaselineSeconds: Double? = null,
    /** Low emission and urban-toll zone notices evaluated locally for this Car route. */
    val emissionZones: List<RouteEmissionZoneWarning> = emptyList(),
    /** Place name captured when guidance started, used by background notifications when no UI is open. */
    val placeName: String? = null,
    /** Fixed enforcement cameras on this Car route after the country rules; null until checked, or for other modes. */
    val cameras: RouteCameras? = null,
    /** Active enforcement camera or danger-zone warning during Car guidance; null otherwise. */
    val cameraWarning: CameraWarning? = null,
    /** Tunnel stretches and per-edge road speeds traced for the active road route. */
    val routeTunnels: RouteTunnels = RouteTunnels(),
    /** True while [position] is dead-reckoned without a fresh real GPS fix. */
    val positionEstimated: Boolean = false,
    /** True while dead-reckoning inside a tunnel. */
    val tunnelEstimated: Boolean = false,
    /** True when dead-reckoning stopped at the end of a tunnel awaiting a real GPS fix. */
    val waitingAtTunnelEnd: Boolean = false,
    /** True while advancing in a short outside-tunnel GPS gap (<= 10 s). */
    val estimatingOutside: Boolean = false,
    /** Last real (non-estimated) position received; never holds a dead-reckoned estimate. */
    val realPosition: GeoPoint? = position,
    /** Last real (non-estimated) [RouteProgress] computed from a real fix; never holds an estimate. */
    val realProgress: RouteProgress? = progress,
    /** Elapsed time without a real GPS fix during road guidance. */
    val signalQuietFor: Duration = Duration.ZERO,
    /** Saved route or opened GPX track being followed by this session; null for ordinary place routes. */
    val savedRoute: SavedRouteTarget? = null,
) {
    /** True when this guidance session is following a saved route or opened GPX track. */
    val isSavedRoute: Boolean get() = savedRoute != null

    /**
     * Last real (non-estimated) position and its matching [RouteProgress] on the active road route,
     * or null when no real position is known. Never returns an estimated position or progress.
     */
    internal fun realPositionAndProgress(): Pair<GeoPoint, RouteProgress?>? {
        val pos = (if (positionEstimated) realPosition else position) ?: realPosition ?: return null
        if (!guiding) return pos to null
        val route = (status as? RouteStatus.Found)?.route
        val prog =
            if (!positionEstimated) {
                progress ?: route?.takeIf { it.points.size >= 2 }?.let { routeProgress(it, pos) }
            } else {
                realProgress ?: route?.takeIf { it.points.size >= 2 }?.let { routeProgress(it, pos) }
            }
        return pos to prog
    }

    /**
     * Whether the route can guide the user ([DirectionsController.startGuidance]): a found route
     * from their own position to the place, not one from a chosen start or back to them.
     */
    val canGuide: Boolean get() = status is RouteStatus.Found && from == null && !reversed && position != null

    /** Whether a found public transport trip can be followed live ([DirectionsController.startGuidance]). */
    val canFollowTransit: Boolean get() = (status as? RouteStatus.TransitFound)?.selectedTrip != null

    /** The route's other end than the place: [from], else the user's position once known. */
    val origin: GeoPoint? get() = from?.point ?: position

    /** Whether another intermediate stop can still be added (up to [MAX_ROUTE_STOPS], not in [TravelMode.Transit]). */
    val canAddStop: Boolean get() = mode != TravelMode.Transit && stops.size < MAX_ROUTE_STOPS

    /** Whether another `through` shaping point can still be added (up to [MAX_ROUTE_THROUGH_POINTS], not in [TravelMode.Transit]). */
    val canAddThroughPoint: Boolean get() = mode != TravelMode.Transit && throughPoints.size < MAX_ROUTE_THROUGH_POINTS

    /** Whether **Best order** optimization can run ([MIN_STOPS_TO_OPTIMIZE]+ stops, known origin, not Transit or guiding). */
    val canOptimizeStops: Boolean
        get() = mode != TravelMode.Transit && stops.size >= MIN_STOPS_TO_OPTIMIZE && origin != null && !guiding

    /** Whether another stop can be inserted while guiding ([stopsAhead] under [MAX_ROUTE_STOPS]). */
    val canAddGuidedStop: Boolean get() =
        !isSavedRoute && guiding && stopsAhead.size < MAX_ROUTE_STOPS && realPositionAndProgress() != null &&
            status is RouteStatus.Found

    /** The stops still ahead during guidance, or all planned stops while not guiding (always empty in [TravelMode.Transit]). */
    val stopsAhead: List<RouteStop>
        get() =
            if (mode == TravelMode.Transit) {
                emptyList()
            } else if (guiding) {
                stops.drop(reachedStops)
            } else {
                stops
            }

    /** The `through` points still ahead during guidance, or all planned `through` points while planning (empty in Transit). */
    val throughPointsAhead: List<RouteThroughPoint>
        get() =
            if (mode == TravelMode.Transit) {
                emptyList()
            } else if (guiding) {
                throughPoints.drop(passedThrough)
            } else {
                throughPoints
            }

    /** All waypoints (endpoints, stops, and `through` shaping points) in route order, or null while [origin] is missing. */
    fun routeWaypoints(): List<RouteWaypoint>? {
        val other = origin ?: return null
        val firstEnd = if (reversed) place else other
        val lastEnd = if (reversed) other else place
        if (mode == TravelMode.Transit) {
            return listOf(RouteWaypoint(firstEnd), RouteWaypoint(lastEnd))
        }
        return buildList {
            add(RouteWaypoint(firstEnd))
            for (leg in 0..stops.size) {
                for (tp in throughPoints) {
                    if (tp.legIndex == leg) add(RouteWaypoint(tp.point, through = true))
                }
                for (bp in bypassPoints) {
                    if (bp.legIndex == leg) add(RouteWaypoint(bp.point, through = true))
                }
                if (leg < stops.size) {
                    add(RouteWaypoint(stops[leg].point))
                }
            }
            add(RouteWaypoint(lastEnd))
        }
    }

    /** All waypoints' points in the order the route goes (start, stops, through points, end), or null while [origin] is missing. */
    fun routePoints(): List<GeoPoint>? = routeWaypoints()?.map { it.point }

    /** The found route the map still has to fit, once per route. */
    val routeToFit: RouteStatus.Found? get() = (status as? RouteStatus.Found)?.takeIf { !routeFitted }

    /** Currently active public transport itinerary drawn on the map (full vehicle run when open, else selected trip). */
    val shownTransitLine: TransitItinerary?
        get() =
            (status as? RouteStatus.TransitFound)?.let { found ->
                (found.tripRun as? TransitRunState.Found)?.run?.itinerary ?: found.selectedTrip
            }

    /** The active transit itinerary when the map still has to fit it into view. */
    val transitTripToFit: TransitItinerary?
        get() = shownTransitLine?.takeIf { !guiding && (!routeFitted || fittedTransitId != it.id) }

    /** Currently selected public transport itinerary, if any. */
    val selectedTransit: TransitItinerary? get() = (status as? RouteStatus.TransitFound)?.selectedTrip

    /** Pending map focus from tapping a transit stop or leg, once per tap. */
    val transitFocusToMoveTo: TransitMapFocus?
        get() = transitFocus?.takeIf { it.tapCount != transitFocusMovedForTap }

    /** Highlighted stop point when following a transit trip or when the user tapped a stop in the trip page or full run. */
    val focusedTransitStop: GeoPoint?
        get() =
            if (guiding && mode == TravelMode.Transit) {
                transitProgress?.nextStop?.point
            } else {
                (transitFocus as? TransitMapFocus.Stop)?.point
            }

    /**
     * The start ([origin]) and the place of a route that did not come (none found, no server
     * answered), which the map still has to bring into view, once per request: with no line drawn, a
     * far start's dot (a hotel 100 km off, too far on foot) is otherwise out of sight of the place.
     */
    val endsToFit: Pair<GeoPoint, GeoPoint>?
        get() {
            val failed = status is RouteStatus.NoRoute || status == RouteStatus.Unreachable
            return origin?.takeIf { failed && !routeFitted }?.let { it to place }
        }

    /** All points (ends and any stops) of a route that did not come, which the map still has to bring into view. */
    val pointsToFit: List<GeoPoint>?
        get() {
            val failed = status is RouteStatus.NoRoute || status == RouteStatus.Unreachable
            if (!failed || routeFitted) return null
            return if (mode == TravelMode.Transit) {
                origin?.let { other -> if (reversed) listOf(place, other) else listOf(other, place) }
            } else {
                routePoints()
            }
        }

    /** The steps the route sheet lists: the found route's. */
    val steps: List<RouteStep> get() = (status as? RouteStatus.Found)?.route?.steps.orEmpty()

    /** The step the map marks: the one the user tapped in the list, until another route comes. */
    val markedStep: RouteStep? get() = shownStep?.let { steps.getOrNull(it) }

    /**
     * The tap the map still has to move to [markedStep] for, once per tap: coming back from Settings or
     * a recreated activity keeps the user's pan, a tap on the same step again moves the map again.
     */
    val stepTapToMoveTo: Int? get() = stepTaps.takeIf { markedStep != null && it != mapMovedForTap }
}

/**
 * Directions from the user's position to an open place, or back from it once the user swaps them, for
 * the life of the process: one route at a time, asked again when the mode or the direction changes (a
 * newer request replaces one still running), the last mode kept for the next place, which starts from
 * the user again. A place the user chose to start from ([chooseStart]) serves every other place's
 * directions instead of the user's position until the user clears it: kept for the process, as the
 * mode, so the start of a day out (a hotel, a station) serves the places looked at from there. A step tapped in the route's list is marked on the map until another route
 * comes. A route from the user's position can guide them ([startGuidance]): their place on it from
 * each position ([guide]), and a new route from where they are once they are off it, by itself or on
 * request ([routeAgainFrom]), until they end it; the route keeps guiding them while a new one is asked
 * for and when none comes. Every routing server failing names routing in [health] until one answers,
 * or until the failing route, reroute or transit run closes.
 * A position that has not come within [locatingTimeout] (a permission dialog dismissed, no fix
 * indoors) is missing, for the reason [start]'s whyMissing gives then; one that comes later still
 * starts the route.
 */
class DirectionsController(
    private val routing: Routing,
    private val scope: CoroutineScope,
    private val health: ServiceHealth? = null,
    private val locatingTimeout: Duration = 30.seconds,
    private val timeSource: TimeSource.WithComparableMarks = TimeSource.Monotonic,
    private val clock: Clock = Clock.System,
    private val transit: TransitRouting? = null,
    private val vehicle: () -> VehicleProfile = { VehicleProfile.Default },
    private val work: CoroutineDispatcher = Dispatchers.Default,
    private val emissionZonesProvider: suspend () -> List<EmissionZone> = {
        PlaceTimeZones.ensureLoaded(work)
        EmissionZoneStore.ensureLoaded(work)
        EmissionZoneStore.currentZones()
    },
    private val nowAtPoint: (GeoPoint) -> LocalDateTime = { pt ->
        PlaceClock(clock.now(), TimeZone.currentSystemDefault()).at(pt)
    },
    private val cameraRulesByCountry: () -> Boolean = { true },
    private val cameraWarnings: () -> Boolean = { true },
    private val camerasOnRoute: suspend (Route, Boolean) -> RouteCameras? = { route, followCountryRules ->
        FixedCameraStore.load()?.let { all ->
            val borders = if (followCountryRules) CameraBordersStore.load() else null
            routeCameras(route.points, all, followCountryRules, borders)
        }
    },
    /** The time since boot, sleep included, for the place on a saved route (Android's elapsed realtime). */
    private val bootTime: TimeSource.WithComparableMarks = timeSource,
) {
    private val state = MutableStateFlow<Directions?>(null)
    val directions: StateFlow<Directions?> = state.asStateFlow()

    private val vehicleSizeFlow = MutableStateFlow<VehicleSize?>(null)

    /** The length and height set in My vehicle, which along-route overnight results are hidden by. */
    internal val vehicleSize: StateFlow<VehicleSize?> = vehicleSizeFlow.asStateFlow()

    private val vehicleFuelFlow = MutableStateFlow(vehicle().fuelKey())
    internal val vehicleFuelKey: StateFlow<String?> = vehicleFuelFlow.asStateFlow()

    init {
        health?.whenTriedAgain(ServicePart.Routing) { retryMissing() }
    }

    private val chosen = MutableStateFlow<RouteStart?>(null)

    /** The place the user chose to start directions from; null for their position. */
    val chosenStart: StateFlow<RouteStart?> = chosen.asStateFlow()

    /** What guidance has said aloud, kept with it for the process: a recreated screen does not say it again. */
    val voicePrompts = VoicePrompts()

    /** What guidance has vibrated for, kept with it for the process as [voicePrompts]. */
    val guidanceCues = GuidanceCues()

    /** The mode of the next directions: the one the user picked last, by car at first. */
    private var lastMode = TravelMode.Car
    private var request: Job? = null
    private var tollJob: Job? = null
    private var baselineJob: Job? = null
    private var altOptionsJob: Job? = null
    private var lezJob: Job? = null
    private var cameraJob: Job? = null

    /** The route [Directions.cameras] was checked for and the rule toggle it used, so a state for the same route keeps them. */
    private var camerasFor: Route? = null
    private var camerasForRule: Boolean? = null
    private var routePointAlongFor: Route? = null
    private var routePointAlong: DoubleArray? = null
    private val avoidBaselineCache = LinkedHashMap<BaselineKey, Double>()
    private var savedTrackLines: List<List<GeoPoint>> = emptyList()

    /** Where the user is on the active saved route, kept between positions. */
    private var savedLocator: SavedLineLocator? = null
    private var savedWhyMissing: (() -> NoLocationReason)? = null
    private val tollGeoCache = LinkedHashMap<TollGeoKey, RouteTollGeo>()
    private val routeTunnelsCache = LinkedHashMap<RouteTunnelsKey, RouteTunnels>()
    private val tunnelEstimator = TunnelGuidanceEstimator()
    private var pagingRequest: Job? = null
    private var tripRunRequest: Job? = null
    private var transitReplanJob: Job? = null
    private var transitLiveRunning = false
    private var transitAutoReplannedFor: String? = null
    private var lastTransitFixAt: Instant? = null
    private var transitPlanStart: GeoPoint? = null
    private var lastTransitAnswerMark: TimeMark? = null

    /** Elapsed milliseconds since the last transit plan or live update answered, or null if none yet. */
    internal fun transitAnswerAgeMs(): Long? = lastTransitAnswerMark?.elapsedNow()?.inWholeMilliseconds

    /** Every tap on a step so far, for [Directions.stepTaps]; never goes back, so a tap is never taken for one before it. */
    private var stepTaps = 0
    private var transitFocusTaps = 0

    /** The accuracy of the last position the guidance had, for the progress on a new route from there. */
    private var accuracy: Double? = null

    /** How many positions in a row were off the route guiding the user, for [REROUTE_AFTER_FIXES]. */
    private var offFixes = 0

    /** Where and when the last new route was asked for while guiding the user, for [mayRerouteFrom]. */
    private var rerouted: Pair<GeoPoint, TimeMark>? = null

    /** Point and own timestamp of the last road fix accepted by [guide], for duplicate filtering. */
    private var lastAcceptedPosition: GeoPoint? = null
    private var lastAcceptedMeasuredAt: Instant? = null

    /** The last real fix [guide] accepted on a road or saved route, with its accuracy and when it was measured. */
    private var lastMeasured: Triple<GeoPoint, Double?, ComparableTimeMark>? = null

    private fun resetAcceptedRoadFix() {
        lastAcceptedPosition = null
        lastAcceptedMeasuredAt = null
        lastMeasured = null
    }

    /**
     * The last real, measured position [guide] accepted on this route (never a dead-reckoned
     * estimate), with its accuracy and how long ago it was measured; null before one.
     */
    fun lastMeasuredFix(): MeasuredFix? =
        lastMeasured?.let { (point, accuracyMeters, mark) ->
            MeasuredFix(point, accuracyMeters, mark.elapsedNow().coerceAtLeast(Duration.ZERO))
        }

    /** Every [start] so far, for [Directions.opening]. */
    private var openings = 0

    /** The directions [request] asks the route for, as they were asked. */
    private var asking: Directions? = null

    /** The requests for a route asked so far ([Directions.request]). */
    private var requests = 0
    private var announcements = 0
    private var stopNotices = 0
    private var locating: Job? = null
    private var rebuildingForStopChange = false
    private var pendingStops: List<RouteStop>? = null
    private var pendingStopSources: List<Int>? = null
    private var pendingThrough: List<RouteThroughPoint>? = null
    private var pendingBypass: List<RouteThroughPoint>? = null

    private fun clearPendingStopChange() {
        rebuildingForStopChange = false
        pendingStops = null
        pendingStopSources = null
        pendingThrough = null
        pendingBypass = null
    }

    /**
     * The start the directions to [placeUri] at [place] (the OpenStreetMap element [osm] when known)
     * take instead of the user's position: the chosen one, but not for the place itself (from a hotel
     * to the hotel is the way there from the user).
     */
    fun startFor(
        placeUri: String,
        place: GeoPoint,
        osm: OsmId? = null,
    ): RouteStart? = chosen.value?.takeIf { !it.isPlace(placeUri, place, osm) }

    /**
     * Directions to the other places start from [start] from now on. Open directions are not changed:
     * they are those of the page where the user chose it, to the start itself.
     */
    fun chooseStart(start: RouteStart) {
        chosen.value = start
    }

    /**
     * The user picked [start] in the route panel's search for the start ([DirectionsUi.onChooseOther]): the
     * open directions route from it, the same way round and by the same mode, and it is the chosen
     * start of the places opened next, as Start here on its page makes it. The place itself is no
     * start of its own directions (from a hotel to the hotel): picking it changes nothing.
     */
    fun routeFrom(start: RouteStart) {
        val current = state.value ?: return
        if (current.guiding || start.isPlace(current.placeUri, current.place, current.placeOsm)) return
        chosen.value = start
        ask(
            current.copy(
                from = start,
                reachedStops = 0,
                throughPoints = throughPointsForNewStart(current),
                passedThrough = 0,
                bypassPoints = emptyList(),
                passedBypass = 0,
                emissionBypass = null,
                userChoseDirect = false,
            ),
        )
    }

    /** Directions start from the user's position again. Open directions are started again by the caller. */
    fun clearStart() {
        chosen.value = null
    }

    /**
     * The user asked for the open directions from their position instead of their chosen start: the
     * start they came from is cleared, one chosen since on this page is kept (the caller starts the
     * directions again, from the user for this page's own start).
     */
    fun leaveStart() {
        val from = state.value?.from ?: return
        if (chosen.value == from) chosen.value = null
    }

    /**
     * The page of the chosen start [placeUri] is now called [name] (its card came after Start here
     * took the link's coordinates or text): later directions say the name.
     */
    fun renameStart(
        placeUri: String,
        name: String,
    ) {
        val start = chosen.value ?: return
        if (start.placeUri == placeUri && start.name != name) chosen.value = start.copy(name = name)
    }

    /**
     * Opens directions to [placeUri] at [place], the OpenStreetMap element [placeOsm] when known:
     * from the chosen start ([startFor]) or the user's known [position] at once, else [RouteStatus.Locating] until [located] or [locationMissing]. [reversed]
     * routes from the place back to the start: Try again for a missing position keeps the way round
     * the user swapped the directions to, the page's Directions starts them to the place. A position
     * that has not come within the controller's wait is missing for the reason [whyMissing] gives then
     * (the permission may have been refused meanwhile without the app being told of a change).
     */
    fun start(
        placeUri: String,
        place: GeoPoint,
        position: GeoPoint?,
        reversed: Boolean = false,
        whyMissing: () -> NoLocationReason = { NoLocationReason.NoFix },
        placeOsm: OsmId? = null,
        stops: List<RouteStop> = emptyList(),
        mode: TravelMode = lastMode,
        throughPoints: List<RouteThroughPoint> = emptyList(),
    ) {
        openings += 1
        lastMode = mode
        savedWhyMissing = null
        savedTrackLines = emptyList()
        savedLocator = null
        val cleanStops = if (mode == TravelMode.Transit) emptyList() else stops.take(MAX_ROUTE_STOPS)
        val cleanThrough =
            if (mode == TravelMode.Transit) {
                emptyList()
            } else {
                throughPoints.take(MAX_ROUTE_THROUGH_POINTS).map { it.copy(legIndex = it.legIndex.coerceIn(0, cleanStops.size)) }
            }
        val directions =
            Directions(
                placeUri,
                place,
                mode,
                position,
                RouteStatus.Locating,
                reversed = reversed,
                from = startFor(placeUri, place, placeOsm),
                stops = cleanStops,
                throughPoints = cleanThrough,
                opening = openings,
                placeOsm = placeOsm,
            )
        if (directions.origin != null) {
            ask(directions)
            return
        }
        set(directions)
        locating?.cancel()
        locating =
            scope.launch {
                delay(locatingTimeout)
                locationMissing(whyMissing())
            }
    }

    /**
     * Starts turn-by-turn (or line-only fallback) guidance along an opened [track] in [mode].
     * Waits for a location fix if [position] is null or too coarse/old; once a fresh fine position
     * is known, starts from the nearest point onward when within [NEAR_SAVED_LINE_METERS], or leads
     * to the start first before continuing along the route. When only approximate location is allowed,
     * shows [NoLocationReason.Approximate] immediately instead of waiting.
     */
    fun startSavedRoute(
        track: OpenTrack,
        mode: TravelMode,
        position: GeoPoint?,
        accuracyMeters: Double? = null,
        age: Duration = Duration.ZERO,
        whyMissing: () -> NoLocationReason = { NoLocationReason.NoFix },
    ) {
        val lastPoint = lastValidTrackPointIfEnough(track.track.lines) ?: return
        val chosenMode = if (mode == TravelMode.Transit) TravelMode.Walk else mode
        openings += 1
        lastMode = chosenMode
        offFixes = 0
        rerouted = null
        resetAcceptedRoadFix()
        tunnelEstimator.reset(keepCarriedSpeed = false)
        transitAutoReplannedFor = null
        clearPendingStopChange()
        savedTrackLines = track.track.lines
        savedLocator = null
        savedWhyMissing = whyMissing
        val reasonNow = whyMissing()
        val usablePosition =
            if (reasonNow == NoLocationReason.Approximate) {
                null
            } else {
                position?.takeIf { isGoodSavedFirstFix(accuracyMeters, age) }
            }
        val target = SavedRouteTarget(trackTitle = track.title, line = emptyList())
        val base =
            Directions(
                placeUri = "saved-track:${track.openedAt}",
                place = lastPoint,
                mode = chosenMode,
                position = usablePosition,
                status = if (usablePosition == null) RouteStatus.Locating else RouteStatus.Finding,
                opening = openings,
                guiding = true,
                placeName = track.title,
                savedRoute = target,
            )
        if (usablePosition != null) {
            resolveSavedRoute(base, usablePosition)
            return
        }
        if (reasonNow == NoLocationReason.Approximate) {
            set(base.copy(status = RouteStatus.NoLocation(NoLocationReason.Approximate)))
            return
        }
        set(base)
        locating?.cancel()
        locating =
            scope.launch {
                delay(locatingTimeout)
                locationMissing(whyMissing())
            }
    }

    /**
     * The user's position arrived: it starts directions that wait for it, also once they said it was
     * missing (location access turned on in Settings, a first fix after a long wait). On a saved
     * route, stale or coarse positions are ignored unless only approximate location is allowed.
     */
    fun located(
        position: GeoPoint,
        accuracyMeters: Double? = null,
        age: Duration = Duration.ZERO,
    ) {
        val current = state.value ?: return
        if (current.origin != null || (current.status != RouteStatus.Locating && current.status !is RouteStatus.NoLocation)) return
        if (current.savedRoute != null) {
            if (savedWhyMissing?.invoke() == NoLocationReason.Approximate) {
                if (current.status == RouteStatus.Locating) locationMissing(NoLocationReason.Approximate)
                return
            }
            if (!isGoodSavedFirstFix(accuracyMeters, age)) return
            resolveSavedRoute(current.copy(position = position), position)
        } else {
            ask(current.copy(position = position))
        }
    }

    /** Resumes waiting for a GPS fix on active saved-route guidance after returning from Settings. */
    fun restartSavedRouteLocation(whyMissing: () -> NoLocationReason = { NoLocationReason.NoFix }) {
        val current = state.value ?: return
        if (!current.isSavedRoute || !current.guiding || current.status !is RouteStatus.NoLocation) return
        savedWhyMissing = whyMissing
        if (whyMissing() == NoLocationReason.Approximate) {
            set(current.copy(status = RouteStatus.NoLocation(NoLocationReason.Approximate), request = ++requests))
            return
        }
        val restarted = current.copy(status = RouteStatus.Locating, request = ++requests)
        set(restarted)
        locating?.cancel()
        locating =
            scope.launch {
                delay(locatingTimeout)
                locationMissing(whyMissing())
            }
    }

    private fun isGoodSavedFirstFix(
        accuracyMeters: Double?,
        age: Duration,
    ): Boolean {
        val cleanAcc = accuracyMeters?.takeIf { it.isFinite() && it >= 0.0 }
        return age.coerceAtLeast(Duration.ZERO) <= MAX_FIX_AGE &&
            (cleanAcc == null || cleanAcc <= SAVED_GOOD_ACCURACY_METERS)
    }

    /** The user's position cannot be had for the directions waiting for it, for [reason] ([RouteStatus.NoLocation]). */
    fun locationMissing(reason: NoLocationReason) {
        val current = state.value ?: return
        if (current.status != RouteStatus.Locating) return
        locating?.cancel()
        locating = null
        set(current.copy(status = RouteStatus.NoLocation(reason)))
    }

    /** Asks for the route by [mode] between the same points. */
    fun selectMode(mode: TravelMode) {
        lastMode = mode
        val current = state.value ?: return
        if (current.mode == mode) return
        val changed =
            current.copy(
                mode = mode,
                bypassPoints = emptyList(),
                passedBypass = 0,
                emissionBypass = null,
                userChoseDirect = false,
            )
        if (changed.origin != null) ask(changed) else set(changed)
    }

    /**
     * Swaps the start and the destination and reverses all intermediate stops: the route from the
     * place back to the user's position (to the chosen start), or to the place again. Asked at once
     * from a known position; one still awaited serves the swapped directions when it comes.
     */
    fun swap() {
        val current = state.value ?: return
        val swappedThrough = reversedThroughPoints(current.throughPoints, current.stops.size)
        val changed =
            current.copy(
                reversed = !current.reversed,
                stops = current.stops.reversed(),
                reachedStops = 0,
                throughPoints = swappedThrough,
                passedThrough = 0,
                bypassPoints = emptyList(),
                passedBypass = 0,
                emissionBypass = null,
                userChoseDirect = false,
            )
        if (changed.origin != null) ask(changed) else set(changed)
    }

    /**
     * Adds [stop] to a planned route (up to [MAX_ROUTE_STOPS] stops) and asks again if an origin is
     * known. When [insertAfterEarlierStops] is true, places [stop] after any stops already earlier
     * along the route (comparing against [routeAlongMeters] on [searchedRoute] or projecting onto
     * the current route) rather than appending it at the end.
     */
    fun addStop(
        stop: RouteStop,
        insertAfterEarlierStops: Boolean = false,
        routeAlongMeters: Double? = null,
        searchedRoute: Route? = null,
    ) {
        val current = state.value ?: return
        if (current.guiding || !current.canAddStop) return
        val insertIndex =
            if (!insertAfterEarlierStops) {
                current.stops.size
            } else {
                stopInsertIndexAlong(current, current.stops, stop, routeAlongMeters, searchedRoute)
            }
        val target = current.stops.toMutableList().apply { add(insertIndex, stop) }
        val nextReached = if (!insertAfterEarlierStops) current.reachedStops else minOf(current.reachedStops, insertIndex)
        updateStops(
            current = current,
            stops = target,
            reachedStops = nextReached,
            throughPoints = throughPointsOnStopInserted(current.throughPoints, insertIndex),
            passedThrough = current.passedThrough,
        )
    }

    /** Replaces the stop at [index] with [stop] and asks again if an origin is known. */
    fun replaceStop(
        index: Int,
        stop: RouteStop,
    ) {
        val current = state.value ?: return
        if (current.guiding || current.mode == TravelMode.Transit || index !in current.stops.indices) return
        updateStops(
            current = current,
            stops = current.stops.toMutableList().apply { set(index, stop) },
            reachedStops = minOf(current.reachedStops, index),
            passedThrough = current.passedThrough,
        )
    }

    /** Removes the stop at [index] and asks again if an origin is known. */
    fun removeStop(index: Int) {
        val current = state.value ?: return
        if (current.guiding || current.mode == TravelMode.Transit || index !in current.stops.indices) return
        val nextReached = if (index < current.reachedStops) (current.reachedStops - 1).coerceAtLeast(0) else current.reachedStops
        val next = current.stops.toMutableList().apply { removeAt(index) }
        updateStops(
            current = current,
            stops = next,
            reachedStops = nextReached,
            throughPoints = throughPointsOnStopRemoved(current.throughPoints, index),
            passedThrough = current.passedThrough,
        )
    }

    /**
     * Inserts [stop] back at [index] (for Undo after removing a stop) when still under [MAX_ROUTE_STOPS],
     * with the `through` points of before the removal ([throughPoints], on the route the way round it
     * is now) when known: removing the stop moved the points after it onto the leg before it.
     */
    fun restoreStop(
        index: Int,
        stop: RouteStop,
        throughPoints: List<RouteThroughPoint>? = null,
    ) {
        val current = state.value ?: return
        if (current.guiding || !current.canAddStop) return
        val at = index.coerceIn(0, current.stops.size)
        val next = current.stops.toMutableList().apply { add(at, stop) }
        val through = throughPoints ?: throughPointsOnStopInserted(current.throughPoints, at)
        updateStops(
            current = current,
            stops = next,
            reachedStops = minOf(current.reachedStops, at),
            throughPoints = through,
            passedThrough = if (throughPoints == null) current.passedThrough else 0,
        )
    }

    /** Moves the stop at [fromIndex] to [toIndex] and asks again if an origin is known. */
    fun moveStop(
        fromIndex: Int,
        toIndex: Int,
    ) {
        val current = state.value ?: return
        if (current.guiding || current.mode == TravelMode.Transit || fromIndex !in current.stops.indices ||
            toIndex !in current.stops.indices ||
            fromIndex == toIndex
        ) {
            return
        }
        val reordered = current.stops.toMutableList().apply { add(toIndex, removeAt(fromIndex)) }
        val nextReached = minOf(current.reachedStops, fromIndex, toIndex)
        updateStops(current, reordered, nextReached, emptyList())
    }

    /**
     * Replaces all intermediate stops with [stops] (capped to [MAX_ROUTE_STOPS]) and asks again if an
     * origin is known; the `through` points become [throughPoints] (none by default: they were laid
     * on the legs of the other stops), as Undo after **Best order** brings them back.
     */
    fun setStops(
        stops: List<RouteStop>,
        throughPoints: List<RouteThroughPoint> = emptyList(),
    ) {
        val current = state.value ?: return
        if (current.guiding || current.mode == TravelMode.Transit) return
        updateStops(current, stops.take(MAX_ROUTE_STOPS), 0, throughPoints.take(MAX_ROUTE_THROUGH_POINTS))
    }

    /**
     * Inserts a `through` shaping point near [point] into the active planned road route, snapping it
     * to the returned route line on success and keeping the existing route on failure. Its leg and
     * order come from [grabbed], the place on the line the finger took it from (the point itself when
     * added from a place page): a drop nearer another leg of a route that runs beside itself stays on
     * the leg it was dragged from.
     */
    fun addThroughPoint(
        point: GeoPoint,
        grabbed: GeoPoint = point,
        onResult: (RouteDragEditOutcome) -> Unit = {},
    ) {
        val current = state.value ?: return
        val found = current.status as? RouteStatus.Found ?: return
        if (current.guiding || current.origin == null || current.mode == TravelMode.Transit) return
        if (!current.canAddThroughPoint) {
            onResult(RouteDragEditOutcome.KeptPrevious("You can add up to $MAX_ROUTE_THROUGH_POINTS route points"))
            return
        }
        val (legIndex, insertIdx) = throughPointInsertion(found.route, current.stops.size, current.throughPoints, grabbed)
        val nextThrough = current.throughPoints.toMutableList().apply { add(insertIdx, RouteThroughPoint(point, legIndex)) }
        editThroughPoints(current, nextThrough, onResult)
    }

    /**
     * Moves an existing `through` point at [index] to [point], keeping the existing route on failure:
     * it is taken out and put in again where [point] lies along the route, so a point dragged past
     * another point or a stop is asked for in its new order and on its new leg (a leg nearer by less
     * than [THROUGH_LEG_SWITCH_METERS] than its own keeps it on its own).
     */
    fun moveThroughPoint(
        index: Int,
        point: GeoPoint,
        onResult: (RouteDragEditOutcome) -> Unit = {},
    ) {
        val current = state.value ?: return
        val found = current.status as? RouteStatus.Found ?: return
        if (current.guiding || current.mode == TravelMode.Transit || current.origin == null) return
        if (index !in current.throughPoints.indices) return
        val others = current.throughPoints.filterIndexed { i, _ -> i != index }
        val oldLeg = current.throughPoints[index].legIndex
        val (legIndex, insertIdx) = throughPointInsertion(found.route, current.stops.size, others, point, keepLeg = oldLeg)
        val nextThrough = others.toMutableList().apply { add(insertIdx, RouteThroughPoint(point, legIndex)) }
        editThroughPoints(current, nextThrough, onResult)
    }

    /** Removes the `through` point at [index], keeping the existing route on failure. */
    fun removeThroughPoint(
        index: Int,
        onResult: (RouteDragEditOutcome) -> Unit = {},
    ) {
        val current = state.value ?: return
        if (current.guiding || current.mode == TravelMode.Transit || current.status !is RouteStatus.Found || current.origin == null) return
        if (index !in current.throughPoints.indices) return
        val nextThrough = current.throughPoints.filterIndexed { i, _ -> i != index }
        editThroughPoints(current, nextThrough, onResult)
    }

    /** Restores a `through`-point edit captured in [snapshot] (instant when nothing else changed, else re-asks). */
    fun restoreThroughEdit(snapshot: RouteThroughSnapshot) {
        val now = state.value ?: return
        if (now.guiding || now.opening != snapshot.opening || now.mode == TravelMode.Transit) return
        val prev = snapshot.previousDirections
        if (now.mode == snapshot.mode &&
            now.reversed == snapshot.reversed &&
            now.from == snapshot.from &&
            now.stops == snapshot.stops &&
            now.vehicle == prev.vehicle
        ) {
            cancelJobs()
            asking = null
            val restored = prev.copy(request = ++requests, routeFitted = true, cameras = null, cameraWarning = null)
            state.value = restored
            if (restored.status != RouteStatus.Unreachable) health?.recovered(ServicePart.Routing)
            val found = restored.status as? RouteStatus.Found
            if (found != null) {
                val waypoints = found.askedWaypoints.ifEmpty { restored.routeWaypoints().orEmpty() }
                launchCarRouteExtras(
                    route = found.route,
                    server = found.server,
                    waypoints = waypoints,
                    activeVehicle = restored.vehicle,
                    directions = restored,
                    allowBaseline = true,
                    skipEmissionZoneLaunch = restored.emissionZones.isNotEmpty(),
                )
            }
            return
        }
        val restoredThrough =
            if (now.reversed == snapshot.reversed && now.stops == snapshot.stops) {
                prev.throughPoints
            } else if (now.reversed != snapshot.reversed && now.stops == snapshot.stops.reversed()) {
                reversedThroughPoints(prev.throughPoints, now.stops.size)
            } else {
                return
            }
        ask(now.copy(throughPoints = restoredThrough, passedThrough = 0), preserveRouteFit = true)
    }

    /**
     * Asks Valhalla `/optimized_route` to reorder 3+ intermediate stops between the fixed start and
     * destination. Invokes [onOptimized] with the previous stops and whether the order changed if
     * the request completes while this route is still open.
     */
    fun optimizeStops(onOptimized: (previousStops: List<RouteStop>, changed: Boolean) -> Unit = { _, _ -> }) {
        val current = state.value ?: return
        if (!current.canOptimizeStops) return
        val optimizer = routing as? OptimizedRouting ?: return
        // Only the start, the stops and the end: `through` and LEZ-bypass points sent as stops
        // would come back as stops of their own, and the order would not fit the stops.
        val points =
            current
                .copy(
                    throughPoints = emptyList(),
                    passedThrough = 0,
                    bypassPoints = emptyList(),
                    passedBypass = 0,
                ).routePoints() ?: return
        val activeVehicle = activeVehicleFor(current.mode)
        cancelJobs()
        val asked =
            current.copy(
                status = RouteStatus.Finding,
                routeFitted = false,
                fittedTransitId = null,
                shownStep = null,
                transitFocus = null,
                request = ++requests,
                vehicle = activeVehicle,
                tollsPending = false,
                routeCountries = emptySet(),
                tolledCountries = emptySet(),
                nonVignetteTollSteps = null,
                avoidBaselineSeconds = null,
                emissionZones = emptyList(),
                cameras = null,
                cameraWarning = null,
                routeTunnels = RouteTunnels(),
                bypassPoints = emptyList(),
                passedBypass = 0,
                emissionBypass = null,
            )
        state.value = asked
        asking = asked
        request =
            scope.launch {
                val answer = optimizer.optimizeRoute(points, asked.mode, activeVehicle ?: VehicleProfile.Default)
                val now = state.value
                if (asking !== asked || now == null) return@launch
                when (answer) {
                    is OptimizedRouteAnswer.Found -> {
                        health?.recovered(ServicePart.Routing)
                        val validOrder =
                            answer.orderedStopIndices.size == asked.stops.size &&
                                answer.orderedStopIndices.toSet() == asked.stops.indices.toSet()
                        val reordered =
                            if (validOrder) {
                                answer.orderedStopIndices.map { asked.stops[it] }
                            } else {
                                asked.stops
                            }
                        val changed = reordered != asked.stops
                        if (!changed && asked.throughPoints.isNotEmpty()) {
                            // Already in best order: the route keeps its `through` (and any bypass) points.
                            onOptimized(asked.stops, false)
                            if (current.bypassPoints.isNotEmpty()) {
                                val restored = current.copy(request = ++requests)
                                state.value = restored
                                val found = restored.status as? RouteStatus.Found
                                if (found != null) {
                                    val wps = found.askedWaypoints.ifEmpty { restored.routeWaypoints().orEmpty() }
                                    launchCarRouteExtras(
                                        route = found.route,
                                        server = found.server,
                                        waypoints = wps,
                                        activeVehicle = activeVehicle,
                                        directions = restored,
                                        allowBaseline = true,
                                        skipEmissionZoneLaunch = restored.emissionZones.isNotEmpty(),
                                    )
                                }
                            } else {
                                ask(now)
                            }
                            return@launch
                        }
                        val cleanDirections =
                            now.copy(
                                stops = reordered,
                                reachedStops = 0,
                                throughPoints = emptyList(),
                                passedThrough = 0,
                                bypassPoints = emptyList(),
                                passedBypass = 0,
                                emissionBypass = null,
                                userChoseDirect = if (changed) false else now.userChoseDirect,
                            )
                        val cleanWaypoints = cleanDirections.routeWaypoints() ?: points.map { RouteWaypoint(it) }
                        val cleanPoints = cleanWaypoints.map { it.point }
                        val rawStatus =
                            RouteStatus.Found(
                                answer.route,
                                answer.server,
                                cleanPoints,
                                askedWaypoints = cleanWaypoints,
                            )
                        val fullVehicle = vehicle().sanitized()
                        val outcome =
                            resolveAlternativesAndZones(
                                mode = asked.mode,
                                rawStatus = rawStatus,
                                waypoints = cleanWaypoints,
                                stopsCount = reordered.size,
                                fullVehicle = fullVehicle,
                                activeVehicle = activeVehicle,
                                allowAutoTake = !cleanDirections.userChoseDirect,
                                allowThroughSearch = !cleanDirections.userChoseDirect,
                            )
                        val latest = state.value
                        if (asking !== asked || latest == null) return@launch
                        val latestVehicle = vehicle().sanitized()
                        if (asked.mode == TravelMode.Car && latestVehicle != fullVehicle && latest.origin != null) {
                            onOptimized(asked.stops, changed)
                            ask(
                                latest.copy(
                                    stops = reordered,
                                    reachedStops = 0,
                                    throughPoints = emptyList(),
                                    passedThrough = 0,
                                    bypassPoints = emptyList(),
                                    passedBypass = 0,
                                    emissionBypass = null,
                                    userChoseDirect = if (changed) false else latest.userChoseDirect,
                                ),
                            )
                            return@launch
                        }
                        val finalWaypoints =
                            cleanDirections
                                .copy(
                                    bypassPoints = outcome.bypassPoints,
                                    passedBypass = 0,
                                ).routeWaypoints() ?: cleanWaypoints
                        val finalStatus = outcome.status.copy(askedWaypoints = finalWaypoints)
                        val updated =
                            applyCarRouteExtras(
                                base =
                                    latest.copy(
                                        status = finalStatus,
                                        stops = reordered,
                                        reachedStops = 0,
                                        throughPoints = emptyList(),
                                        passedThrough = 0,
                                        bypassPoints = outcome.bypassPoints,
                                        passedBypass = 0,
                                        emissionBypass = outcome.bypass,
                                        userChoseDirect = cleanDirections.userChoseDirect,
                                    ),
                                route = finalStatus.route,
                                server = finalStatus.server,
                                waypoints = finalWaypoints,
                                activeVehicle = activeVehicle,
                                allowBaseline = true,
                                precomputedEmissionZones = outcome.selectedWarnings,
                            )
                        state.value = updated
                        onOptimized(asked.stops, changed)
                        launchCarRouteExtras(
                            route = finalStatus.route,
                            server = finalStatus.server,
                            waypoints = finalWaypoints,
                            activeVehicle = activeVehicle,
                            directions = updated,
                            allowBaseline = true,
                            skipEmissionZoneLaunch = outcome.selectedWarnings != null,
                        )
                    }

                    is OptimizedRouteAnswer.NoRoute -> {
                        health?.recovered(ServicePart.Routing)
                        state.value = now.copy(status = RouteStatus.NoRoute(answer.reason))
                    }

                    OptimizedRouteAnswer.Unreachable -> {
                        health?.failed(ServicePart.Routing)
                        state.value = now.copy(status = RouteStatus.Unreachable)
                    }
                }
            }
    }

    private fun updateStops(
        current: Directions,
        stops: List<RouteStop>,
        reachedStops: Int,
        throughPoints: List<RouteThroughPoint> = current.throughPoints,
        passedThrough: Int = 0,
    ) {
        val cleanThrough = throughPoints.map { it.copy(legIndex = it.legIndex.coerceIn(0, stops.size)) }
        val cleanPassed = passedThrough.coerceIn(0, cleanThrough.size)
        val changed =
            current.copy(
                stops = stops,
                reachedStops = reachedStops,
                throughPoints = cleanThrough,
                passedThrough = cleanPassed,
                bypassPoints = emptyList(),
                passedBypass = 0,
                emissionBypass = null,
            )
        if (changed.origin != null) ask(changed) else set(changed)
    }

    private fun editThroughPoints(
        current: Directions,
        nextThrough: List<RouteThroughPoint>,
        onResult: (RouteDragEditOutcome) -> Unit,
    ) {
        val snapshot =
            RouteThroughSnapshot(
                opening = current.opening,
                mode = current.mode,
                reversed = current.reversed,
                from = current.from,
                stops = current.stops,
                previousDirections = current,
            )
        val clampedThrough =
            nextThrough
                .take(MAX_ROUTE_THROUGH_POINTS)
                .map { it.copy(legIndex = it.legIndex.coerceIn(0, current.stops.size)) }
        val targetDirections = current.copy(stops = current.stops, reachedStops = 0, throughPoints = clampedThrough, passedThrough = 0)
        val waypoints = targetDirections.routeWaypoints() ?: return
        val activeVehicle = activeVehicleFor(current.mode)
        cancelJobs()
        tollGeoCache.clear()
        val asked =
            targetDirections.copy(
                status = RouteStatus.Finding,
                routeFitted = true,
                fittedTransitId = null,
                shownStep = null,
                transitFocus = null,
                request = ++requests,
                vehicle = activeVehicle,
                tollsPending = false,
                routeCountries = emptySet(),
                tolledCountries = emptySet(),
                nonVignetteTollSteps = null,
                avoidBaselineSeconds = null,
                emissionZones = emptyList(),
                cameras = null,
                cameraWarning = null,
                routeTunnels = RouteTunnels(),
            )
        state.value = asked
        asking = asked
        request =
            scope.launch {
                val answer = routeWithAlternatives(waypoints, asked.mode, activeVehicle)
                val now = state.value
                if (asking !== asked || now == null) return@launch
                val status = statusOf(answer, reportFailure = false, waypoints = waypoints)
                if (status is RouteStatus.Found) {
                    val snappedThrough = snapThroughPointsToRoute(status.route, clampedThrough, current.stops.size)
                    val fullVehicle = vehicle().sanitized()
                    val outcome =
                        resolveAlternativesAndZones(
                            mode = asked.mode,
                            rawStatus = status,
                            waypoints = waypoints,
                            stopsCount = current.stops.size,
                            fullVehicle = fullVehicle,
                            activeVehicle = activeVehicle,
                            allowAutoTake = !asked.userChoseDirect,
                            allowThroughSearch = false,
                        )
                    val resolvedStatus = outcome.status
                    val precomputedZones = outcome.selectedWarnings
                    // The emission zones above wait for work: the route may have been closed, changed or
                    // undone meanwhile, and this answer then must not replace it, as in ask().
                    val latest = state.value
                    if (asking !== asked || latest == null) return@launch
                    val snappedBypass =
                        snapThroughPointsToRoute(
                            resolvedStatus.route,
                            latest.bypassPoints.drop(latest.passedBypass),
                            current.stops.size,
                        )
                    val nextBypass =
                        outcome.bypass
                            ?: preservedEmissionBypass(
                                previousBypass = latest.emissionBypass,
                                bypassPoints = snappedBypass,
                                passedBypass = 0,
                                routesCount = resolvedStatus.routes.size,
                                selectedIndex = resolvedStatus.selectedIndex,
                            )
                    val finalBase =
                        latest.copy(
                            status = resolvedStatus,
                            stops = current.stops,
                            reachedStops = 0,
                            throughPoints = snappedThrough,
                            passedThrough = 0,
                            bypassPoints = snappedBypass,
                            passedBypass = 0,
                            emissionBypass = nextBypass,
                            routeFitted = true,
                        )
                    val updated =
                        applyCarRouteExtras(
                            base = finalBase,
                            route = resolvedStatus.route,
                            server = resolvedStatus.server,
                            waypoints = waypoints,
                            activeVehicle = activeVehicle,
                            allowBaseline = true,
                            precomputedEmissionZones = precomputedZones,
                        )
                    state.value = updated
                    launchCarRouteExtras(
                        route = resolvedStatus.route,
                        server = resolvedStatus.server,
                        waypoints = waypoints,
                        activeVehicle = activeVehicle,
                        directions = updated,
                        allowBaseline = true,
                        skipEmissionZoneLaunch = precomputedZones != null && vehicle().sanitized() == fullVehicle,
                    )
                    onResult(RouteDragEditOutcome.Applied(snapshot))
                } else {
                    val restored = snapshot.previousDirections.copy(routeFitted = true, cameras = null, cameraWarning = null)
                    state.value = restored
                    if (restored.status != RouteStatus.Unreachable) health?.recovered(ServicePart.Routing)
                    val restoredFound = restored.status as? RouteStatus.Found
                    val restoredWaypoints = restored.routeWaypoints()
                    if (restoredFound != null && restoredWaypoints != null) {
                        launchCarRouteExtras(
                            route = restoredFound.route,
                            server = restoredFound.server,
                            waypoints = restoredWaypoints,
                            activeVehicle = restored.vehicle,
                            directions = restored,
                            allowBaseline = true,
                        )
                    }
                    val message = routeDragFailureMessage(status)
                    onResult(RouteDragEditOutcome.KeptPrevious(message))
                }
            }
    }

    /**
     * The user tapped the step at [index] of the route's list: the map shows where it is. A route still
     * to be fitted (found with the sheet at its top) is not fitted after it, over the step.
     */
    fun showStep(index: Int) {
        val current = state.value ?: return
        if (index !in current.steps.indices) return
        stepTaps += 1
        state.value = current.copy(shownStep = index, stepTaps = stepTaps, routeFitted = true)
    }

    /** The map has moved to the step of [tap] (or started to: a move cut short counts too). */
    fun mapMovedToStep(tap: Int) {
        val current = state.value ?: return
        if (tap > current.mapMovedForTap) state.value = current.copy(mapMovedForTap = tap)
    }

    /**
     * The route guides the user from here on: where they are on it ([Directions.progress] or
     * [Directions.transitProgress]) from their [position] now and each one [guide] gets, as Google
     * Maps' Start. Supports found road routes ([Directions.canGuide]) and selected public transport
     * trips ([Directions.canFollowTransit]).
     */
    fun startGuidance(
        position: GeoPoint?,
        accuracyMeters: Double? = null,
        measuredAt: Instant? = null,
        placeName: String? = null,
        age: Duration = Duration.ZERO,
    ) {
        val current = state.value ?: return
        if (current.guiding) return
        val resolvedName = placeName?.takeIf { it.isNotBlank() } ?: current.placeName
        if (current.canFollowTransit) {
            val found = current.status as? RouteStatus.TransitFound ?: return
            val trip = found.selectedTrip ?: return
            offFixes = 0
            rerouted = null
            resetAcceptedRoadFix()
            val now = clock.now()
            val pos = position ?: current.position
            lastTransitFixAt =
                when {
                    position != null -> measuredAt ?: now
                    current.position != null -> now
                    else -> null
                }
            val fixedOrigin =
                current.origin ?: trip.legs
                    .firstOrNull()
                    ?.from
                    ?.point
            val dest =
                if (current.reversed) {
                    current.from?.point ?: fixedOrigin ?: trip.legs
                        .lastOrNull()
                        ?.to
                        ?.point ?: current.place
                } else {
                    current.place
                }
            transitPlanStart = if (current.reversed) current.place else fixedOrigin
            val evalPos = activeTransitPosition(pos, now)
            val tProg = computeTransitProgress(trip, dest, evalPos, now)
            // If the user explicitly starts an already-disrupted trip, show Re-plan without replacing it unasked.
            transitAutoReplannedFor = if (tProg.missedOrCancelled) "${trip.id}:${tProg.legIndex}" else null
            state.value =
                current.copy(
                    guiding = true,
                    position = pos,
                    shownStep = null,
                    routeFitted = true,
                    progress = null,
                    transitProgress = tProg,
                    transitDestination = dest,
                    arrivedAt = now.takeIf { tProg.kind == TransitStepKind.Arrived },
                    rerouting = false,
                    noNewRoute = null,
                    placeName = resolvedName,
                )
            return
        }
        if (!current.canGuide) return
        baselineJob?.cancel()
        baselineJob = null
        offFixes = 0
        rerouted = null
        resetAcceptedRoadFix()
        transitAutoReplannedFor = null
        clearPendingStopChange()
        tunnelEstimator.reset(keepCarriedSpeed = false)
        val foundRoute = (current.status as? RouteStatus.Found)?.route
        val followRules = cameraRulesByCountry()
        val keptCameras =
            current.cameras.takeIf {
                current.mode == TravelMode.Car &&
                    foundRoute != null &&
                    camerasFor == foundRoute &&
                    camerasForRule == followRules
            }
        if (current.mode != TravelMode.Car || keptCameras == null) {
            cameraJob?.cancel()
            cameraJob = null
        }
        val started =
            current.copy(
                guiding = true,
                shownStep = null,
                routeFitted = true,
                progress = null,
                realProgress = null,
                transitProgress = null,
                arrivedAt = null,
                placeName = resolvedName,
                cameras = keptCameras,
                cameraWarning = null,
                positionEstimated = false,
                tunnelEstimated = false,
                waitingAtTunnelEnd = false,
                estimatingOutside = false,
                realPosition = position ?: current.realPosition ?: current.position,
                signalQuietFor = Duration.ZERO,
            )
        state.value = started
        if (current.mode == TravelMode.Car && foundRoute != null && keptCameras == null) {
            launchCameraCheck(foundRoute, followRules)
        }
        if (position != null && !guide(position, accuracyMeters, measuredAt, age)) {
            val route = (started.status as? RouteStatus.Found)?.route
            val prog = route?.takeIf { it.points.size >= 2 }?.let { routeProgress(it, position, accuracyMeters = accuracyMeters) }
            if (prog != null) {
                state.value =
                    started.copy(
                        progress = prog,
                        realProgress = prog,
                        position = position,
                        realPosition = position,
                        cameraWarning = computeCameraWarning(started, route, prog),
                    )
            }
        }
    }

    /**
     * The user's [position] while the route guides them (within [accuracyMeters], when known; [age]
     * since measurement from boot time, clamped to `>= 0`; [measuredAt] is the fix's own timestamp
     * used for duplicate suppression and public transport timetable checks). Fixes older than 5 s or
     * matching the last accepted `(position, measuredAt)` are ignored. Returns whether accepted.
     */
    fun guide(
        position: GeoPoint,
        accuracyMeters: Double? = null,
        measuredAt: Instant? = null,
        age: Duration = Duration.ZERO,
    ): Boolean {
        val current = state.value ?: return false
        if (!current.guiding) return false
        if (current.savedRoute != null && (current.status == RouteStatus.Locating || current.status is RouteStatus.NoLocation)) {
            if (savedWhyMissing?.invoke() == NoLocationReason.Approximate) {
                if (current.status == RouteStatus.Locating) locationMissing(NoLocationReason.Approximate)
                return false
            }
            val clampedAge = age.coerceAtLeast(Duration.ZERO)
            if (!isGoodSavedFirstFix(accuracyMeters, clampedAge)) return false
            located(position, accuracyMeters, clampedAge)
            lastMeasured = Triple(position, accuracyMeters, timeSource.markNow() - clampedAge)
            return true
        }
        val transitTrip = (current.status as? RouteStatus.TransitFound)?.selectedTrip
        if (transitTrip != null && current.mode == TravelMode.Transit) {
            val now = clock.now()
            lastTransitFixAt = measuredAt ?: now
            val prevLeg = current.transitProgress?.legIndex ?: 0
            val dest = current.transitDestination ?: current.place
            val evalPos = activeTransitPosition(position, now)
            val tProg = computeTransitProgress(transitTrip, dest, evalPos, now, prevLeg)
            val arrived = current.arrivedAt ?: now.takeIf { tProg.kind == TransitStepKind.Arrived }
            val updated = current.copy(position = position, realPosition = position, transitProgress = tProg, arrivedAt = arrived)
            state.value = updated
            maybeAutoReplanTransit(updated, transitTrip, tProg)
            return true
        }
        val route = (current.status as? RouteStatus.Found)?.route ?: return false
        val clampedAge = age.coerceAtLeast(Duration.ZERO)
        if (clampedAge > MAX_FIX_AGE) return false
        if (measuredAt != null && position == lastAcceptedPosition && measuredAt == lastAcceptedMeasuredAt) return false
        if (current.savedRoute != null) {
            val bootMark = bootTime.markNow() - clampedAge
            val accepted = guideSavedRoute(current, current.savedRoute, route, position, accuracyMeters, measuredAt, bootMark)
            if (accepted) lastMeasured = Triple(position, accuracyMeters, timeSource.markNow() - clampedAge)
            return accepted
        }
        val nowMark = timeSource.markNow()
        val fixMark = nowMark - clampedAge
        val decision = tunnelEstimator.onRealFix(route, position, accuracyMeters, fixMark, nowMark)
        if (decision is TunnelFixDecision.IgnoreInTunnel) return false
        lastAcceptedPosition = position
        lastAcceptedMeasuredAt = measuredAt
        lastMeasured = Triple(position, accuracyMeters, fixMark)
        accuracy = accuracyMeters
        val progress =
            when (decision) {
                is TunnelFixDecision.AcceptOnRoute -> decision.progress
                is TunnelFixDecision.AcceptOffRoute -> decision.progress
                TunnelFixDecision.IgnoreInTunnel -> return false
            }
        val (reachedStops, passedThrough, passedBypass) = advancePendingStopsForProgress(current, route, position, progress)
        if (decision is TunnelFixDecision.AcceptOnRoute) {
            offFixes = 0
            if (current.rerouting && !rebuildingForStopChange) {
                request?.cancel()
                request = null
                asking = null
            }
            if (!(current.rerouting && rebuildingForStopChange) && current.status != RouteStatus.Unreachable) {
                health?.recovered(ServicePart.Routing)
            }
            state.value =
                current.copy(
                    progress = progress,
                    realProgress = progress,
                    arrivedAt = current.arrivedAt(progress),
                    position = position,
                    realPosition = position,
                    positionEstimated = false,
                    tunnelEstimated = false,
                    waitingAtTunnelEnd = false,
                    estimatingOutside = false,
                    signalQuietFor = Duration.ZERO,
                    reachedStops = reachedStops,
                    passedThrough = passedThrough,
                    passedBypass = passedBypass,
                    rerouting = if (rebuildingForStopChange) current.rerouting else false,
                    noNewRoute = null,
                    cameraWarning = computeCameraWarning(current, route, progress),
                )
            return true
        }
        val offDecision = decision as TunnelFixDecision.AcceptOffRoute
        if (offDecision.countForReroute) {
            offFixes = offDecision.currentAgreeing ?: (offFixes + 1)
        }
        val now =
            current.copy(
                progress = progress,
                realProgress = progress,
                position = position,
                realPosition = position,
                positionEstimated = false,
                tunnelEstimated = false,
                waitingAtTunnelEnd = false,
                estimatingOutside = false,
                signalQuietFor = Duration.ZERO,
                reachedStops = reachedStops,
                passedThrough = passedThrough,
                cameraWarning = null,
                passedBypass = passedBypass,
            )
        state.value = now
        if (!now.rerouting && offDecision.countForReroute && offFixes >= offDecision.requiredFixes && mayRerouteFrom(position)) {
            reroute(now)
        }
        return true
    }

    /**
     * A position on a saved route ([SavedLineLocator.locate]): too coarse, it changes nothing. On the
     * line in its window, the place moves; else the place stays, and after [REROUTE_AFTER_FIXES]
     * positions the user is off the route. Only the first approach leg (before the line was reached
     * once) is routed again by itself; later, Continue from here ([routeAgainFrom]) takes the route up.
     * Before a line-only route is reached from afar (no approach leg), being away from it is not off it.
     */
    private fun guideSavedRoute(
        current: Directions,
        saved: SavedRouteTarget,
        route: Route,
        position: GeoPoint,
        accuracyMeters: Double?,
        measuredAt: Instant?,
        fixMark: ComparableTimeMark,
    ): Boolean {
        val locator = savedLocator?.takeIf { it.route === route } ?: SavedLineLocator(route, startMark = fixMark).also { savedLocator = it }
        val fix = locator.locate(position, accuracyMeters, fixMark) ?: return false
        lastAcceptedPosition = position
        lastAcceptedMeasuredAt = measuredAt
        accuracy = accuracyMeters
        val reached = saved.reachedLine || (fix.onLine && fix.progress.along >= saved.approachMeters)
        if (fix.onLine) {
            offFixes = 0
        } else if (saved.reachedLine || !saved.lineOnly || saved.approachMeters > 0.0) {
            offFixes++
        }
        val offRoute = offFixes >= REROUTE_AFTER_FIXES
        val progress = fix.progress.copy(offRoute = offRoute)
        if (fix.onLine && current.rerouting) {
            request?.cancel()
            request = null
            asking = null
        }
        if (fix.onLine && (!saved.lineOnly || current.noNewRoute == RouteStatus.Unreachable)) {
            health?.recovered(ServicePart.Routing)
        }
        val now =
            current.copy(
                savedRoute = if (reached != saved.reachedLine) saved.copy(reachedLine = true) else saved,
                progress = progress,
                realProgress = progress,
                arrivedAt = current.arrivedAt(progress),
                position = position,
                realPosition = position,
                rerouting = current.rerouting && !fix.onLine,
                noNewRoute = if (fix.onLine) null else current.noNewRoute,
                cameraWarning = computeCameraWarning(current, route, progress),
            )
        state.value = now
        if (offRoute && !now.rerouting && saved.leadsBackByItself && mayRerouteFrom(position)) {
            joinSavedRoute(now, position, saved.joinedAlongMeters)
        }
        return true
    }

    private fun advancePendingStopsForProgress(
        current: Directions,
        route: Route,
        point: GeoPoint,
        progress: RouteProgress,
    ): Triple<Int, Int, Int> {
        val reachedStops = reachedStopCount(route, current.stops, point, progress, current.reachedStops)
        val passedThrough =
            passedThroughCount(
                route = route,
                throughPoints = current.throughPoints,
                stopsCount = current.stops.size,
                position = point,
                progress = progress,
                reachedStops = reachedStops,
                alreadyPassed = current.passedThrough,
            )
        val passedBypass =
            passedThroughCount(
                route = route,
                throughPoints = current.bypassPoints,
                stopsCount = current.stops.size,
                position = point,
                progress = progress,
                reachedStops = reachedStops,
                alreadyPassed = current.passedBypass,
            )
        val pending = pendingStops
        val sources = pendingStopSources
        if (pending != null && sources != null &&
            (reachedStops > current.reachedStops || passedThrough > current.passedThrough || passedBypass > current.passedBypass)
        ) {
            // A stop change is out: what was reached or passed meanwhile leaves the stops it asks for.
            val remaining =
                stopsAndThroughAfterProgress(
                    stops = pending,
                    stopSources = sources,
                    points = pendingThrough.orEmpty(),
                    reachedBefore = reachedStops,
                    passed =
                        current.throughPoints
                            .subList(
                                current.passedThrough.coerceAtMost(passedThrough),
                                passedThrough,
                            ).map { it.point },
                )
            pendingStops = remaining.stops
            pendingStopSources = remaining.stopSources
            pendingThrough = remaining.throughPoints
            if (pendingBypass != null) {
                val bypassPassedPts =
                    current.bypassPoints
                        .subList(
                            current.passedBypass.coerceAtMost(passedBypass),
                            passedBypass,
                        ).map { it.point }
                pendingBypass =
                    stopsAndThroughAfterProgress(
                        stops = pending,
                        stopSources = sources,
                        points = pendingBypass.orEmpty(),
                        reachedBefore = reachedStops,
                        passed = bypassPassedPts,
                    ).throughPoints
            }
        }
        return Triple(reachedStops, passedThrough, passedBypass)
    }

    /**
     * Advances tunnel or short-gap dead-reckoning along the active road route when real GPS fixes
     * stop arriving; safe to call at 1 Hz from UI or [GuidanceService] and idempotent per instant.
     * Never advances [Directions.reachedStops] or [Directions.passedThrough] (real fixes own those).
     */
    fun tickGuidance() {
        val current = state.value ?: return
        // A saved route has no estimated place: it stays until a position comes back on the line.
        if (!current.guiding || current.mode == TravelMode.Transit || current.isSavedRoute) return
        val route = (current.status as? RouteStatus.Found)?.route ?: return
        val tick = tunnelEstimator.tick(route, current.routeTunnels) ?: return
        state.value =
            current.copy(
                progress = tick.progress,
                position = tick.point,
                positionEstimated = true,
                tunnelEstimated = tick.tunnelEstimated,
                waitingAtTunnelEnd = tick.waitingAtTunnelEnd,
                estimatingOutside = tick.estimatingOutside,
                signalQuietFor = tick.signalQuietFor,
                cameraWarning = computeCameraWarning(current, route, tick.progress),
            )
    }

    /**
     * Stops active tunnel/outside-gap estimation immediately (e.g. when location is switched off
     * or permission is revoked) and restores the last real position and progress.
     */
    fun stopEstimation() {
        val current = state.value ?: return
        if (!current.guiding || current.mode == TravelMode.Transit) return
        tunnelEstimator.stopEstimation()
        if (!current.positionEstimated &&
            !current.tunnelEstimated &&
            !current.waitingAtTunnelEnd &&
            !current.estimatingOutside &&
            current.signalQuietFor == Duration.ZERO
        ) {
            return
        }
        val realPos = current.realPosition ?: current.position
        val route = (current.status as? RouteStatus.Found)?.route
        val realProg =
            current.realProgress
                ?: route?.takeIf { it.points.size >= 2 }?.let { r -> realPos?.let { routeProgress(r, it, accuracyMeters = accuracy) } }
        val nextProgress = realProg ?: current.progress
        state.value =
            current.copy(
                position = realPos,
                progress = nextProgress,
                realProgress = realProg ?: current.realProgress,
                positionEstimated = false,
                tunnelEstimated = false,
                waitingAtTunnelEnd = false,
                estimatingOutside = false,
                signalQuietFor = Duration.ZERO,
                cameraWarning = route?.let { computeCameraWarning(current, it, nextProgress) },
            )
    }

    /** Updates live transit progress on wall-clock ticks and auto-replans if a departure or connection was missed. */
    fun tickTransit(now: Instant = clock.now()) {
        val current = state.value ?: return
        if (!current.guiding || current.mode != TravelMode.Transit) return
        val trip = (current.status as? RouteStatus.TransitFound)?.selectedTrip ?: return
        val prevLeg = current.transitProgress?.legIndex ?: 0
        val dest = current.transitDestination ?: current.place
        val evalPos = activeTransitPosition(current.position, now)
        val tProg = computeTransitProgress(trip, dest, evalPos, now, prevLeg)
        val arrived = current.arrivedAt ?: now.takeIf { tProg.kind == TransitStepKind.Arrived }
        val updated = current.copy(transitProgress = tProg, arrivedAt = arrived)
        state.value = updated
        maybeAutoReplanTransit(updated, trip, tProg)
    }

    private fun activeTransitPosition(
        position: GeoPoint?,
        now: Instant,
    ): GeoPoint? =
        position?.takeIf {
            val fixAt = lastTransitFixAt ?: return@takeIf false
            now - fixAt <= TRANSIT_STALE_FIX_AGE
        }

    /**
     * Fetches live delays, platforms and cancellations for the open or followed transit trip
     * (via `/api/v5/trip` per active leg when `tripId`s are present, else `/api/v5/plan`).
     * Automatically triggers [replanTransit] when live updates introduce a missed connection or cancellation while guiding.
     */
    suspend fun refreshTransitLive() {
        val transitClient = transit ?: return
        if (transitLiveRunning) return
        val current = state.value ?: return
        if (current.mode != TravelMode.Transit || current.rerouting) return
        val found = current.status as? RouteStatus.TransitFound ?: return
        if (!current.guiding && !found.tripPageOpen) return
        val trip = found.selectedTrip ?: return
        if (current.guiding && current.transitProgress?.kind == TransitStepKind.Arrived) return
        if (trip.transitLegs.isEmpty()) return

        val expectedOpening = current.opening
        val expectedRequest = current.request
        val wasDisrupted = trip.isDisrupted
        val startLeg =
            if (current.guiding) {
                (current.transitProgress?.legIndex ?: 0).coerceIn(0, trip.legs.lastIndex)
            } else {
                0
            }
        val remainingTransit = trip.legs.drop(startLeg).filter { it.isTransit }
        if (remainingTransit.isEmpty()) return
        val tripIds =
            remainingTransit
                .mapNotNull { it.tripId?.trim()?.takeIf { id -> id.isNotEmpty() } }
                .distinct()
                .take(MAX_LIVE_TRIP_LEGS)

        transitLiveRunning = true
        try {
            var runs: Map<String, TransitTripRun> = emptyMap()
            val refreshedTrip =
                if (tripIds.isNotEmpty()) {
                    coroutineScope {
                        runs =
                            tripIds
                                .map { id -> async { id to transitClient.trip(id, found.plan.server, bypassCache = true) } }
                                .awaitAll()
                                .mapNotNull { (id, ans) -> (ans as? TransitTripRunAnswer.Found)?.let { id to it.run } }
                                .toMap()
                        mergeLiveTripRunIntoItinerary(trip, runs)
                    }
                } else {
                    val boardingLeg = remainingTransit.first()
                    val startFrom =
                        boardingLeg.from.point
                            ?: if (current.guiding) {
                                transitPlanStart ?: if (current.reversed) current.place else (current.origin ?: return)
                            } else {
                                val origin = current.origin ?: return
                                if (current.reversed) current.place else origin
                            }
                    val destTo =
                        if (current.guiding) {
                            current.transitDestination ?: current.place
                        } else {
                            val origin = current.origin ?: return
                            if (current.reversed) origin else current.place
                        }
                    val fallbackTime =
                        TransitTimeChoice(
                            TransitTimeMode.DepartAt,
                            boardingLeg.from.scheduledTime ?: boardingLeg.from.time ?: trip.startTime,
                        )
                    when (val ans = transitClient.plan(startFrom, destTo, fallbackTime, null, bypassCache = true)) {
                        is TransitPlanAnswer.Found -> mergeLivePlanIntoItinerary(trip, ans.plan, startLeg)
                        else -> trip
                    }
                }
            lastTransitAnswerMark = timeSource.markNow()

            val nowState = state.value ?: return
            if (nowState.opening != expectedOpening || nowState.request != expectedRequest) return
            val nowFound = nowState.status as? RouteStatus.TransitFound ?: return
            if (nowFound.selectedTrip?.id != trip.id) return

            val updatedItineraries =
                nowFound.plan.itineraries.mapIndexed { idx, it ->
                    if (idx == nowFound.selectedIndex) refreshedTrip else it
                }
            val updatedRunState =
                when (val curRun = nowFound.tripRun) {
                    is TransitRunState.Found -> {
                        runs[curRun.tripId]?.let { freshRun ->
                            curRun.copy(run = freshRun.copy(itinerary = freshRun.itinerary.copy(id = curRun.run.itinerary.id)))
                        } ?: curRun
                    }

                    else -> {
                        curRun
                    }
                }
            val updatedFound =
                nowFound.copy(
                    plan = nowFound.plan.copy(itineraries = updatedItineraries),
                    tripRun = updatedRunState,
                )
            val nowTime = clock.now()
            val updatedProgress =
                if (nowState.guiding) {
                    val dest = nowState.transitDestination ?: nowState.place
                    computeTransitProgress(
                        refreshedTrip,
                        dest,
                        activeTransitPosition(nowState.position, nowTime),
                        nowTime,
                        nowState.transitProgress?.legIndex ?: 0,
                    )
                } else {
                    nowState.transitProgress
                }
            val nextState =
                nowState.copy(
                    status = updatedFound,
                    transitProgress = updatedProgress,
                    arrivedAt = nowState.arrivedAt ?: nowTime.takeIf { updatedProgress?.kind == TransitStepKind.Arrived },
                )
            state.value = nextState

            if (nextState.guiding && !wasDisrupted && refreshedTrip.isDisrupted && updatedProgress != null) {
                maybeAutoReplanTransit(nextState, refreshedTrip, updatedProgress)
            }
        } finally {
            transitLiveRunning = false
        }
    }

    /** Asks for a fresh public transport plan from the user's current position (or origin) starting now. */
    fun replanTransit() {
        val transitClient = transit ?: return
        val current = state.value ?: return
        if (!current.guiding || current.mode != TravelMode.Transit) return
        val startPoint =
            current.position
                ?: transitPlanStart
                ?: if (current.reversed) current.place else (current.origin ?: return)
        val destPoint =
            current.transitDestination
                ?: if (current.reversed) (current.origin ?: return) else current.place
        val nowTime = clock.now()
        val choice = TransitTimeChoice(TransitTimeMode.DepartAt, nowTime)
        val expectedOpening = current.opening
        val expectedRequest = current.request

        transitReplanJob?.cancel()
        state.value = current.copy(rerouting = true, noNewRoute = null)
        transitReplanJob =
            scope.launch {
                val answer = transitClient.plan(startPoint, destPoint, choice, null, bypassCache = true)
                val nowState = state.value ?: return@launch
                if (nowState.opening != expectedOpening || nowState.request != expectedRequest) return@launch
                when (answer) {
                    is TransitPlanAnswer.Found -> {
                        lastTransitAnswerMark = timeSource.markNow()
                        val viableIdx =
                            answer.plan.itineraries
                                .indexOfFirst { !it.isDisrupted && it.startTime >= nowTime - 60.seconds }
                                .takeIf { it >= 0 }
                        if (!nowState.guiding) {
                            if (viableIdx != null) {
                                health?.recovered(ServicePart.Routing)
                                state.value =
                                    nowState.copy(
                                        status = RouteStatus.TransitFound(answer.plan, selectedIndex = viableIdx, tripPageOpen = true),
                                        transitTime = choice,
                                        rerouting = false,
                                        noNewRoute = null,
                                        routeFitted = false,
                                        fittedTransitId = null,
                                    )
                            } else {
                                if (!hasUnreachableTripRun(nowState)) health?.recovered(ServicePart.Routing)
                                state.value = nowState.copy(rerouting = false)
                            }
                            return@launch
                        }
                        if (viableIdx != null) {
                            health?.recovered(ServicePart.Routing)
                            val newTrip = answer.plan.itineraries[viableIdx]
                            val evalTime = clock.now()
                            val dest = nowState.transitDestination ?: destPoint
                            val evalPos = activeTransitPosition(nowState.position, evalTime)
                            val tProg = computeTransitProgress(newTrip, dest, evalPos, evalTime)
                            transitAutoReplannedFor = if (tProg.missedOrCancelled) "${newTrip.id}:${tProg.legIndex}" else null
                            transitPlanStart = startPoint
                            state.value =
                                nowState.copy(
                                    status = RouteStatus.TransitFound(answer.plan, selectedIndex = viableIdx, tripPageOpen = true),
                                    transitTime = choice,
                                    transitProgress = tProg,
                                    transitDestination = dest,
                                    arrivedAt = nowState.arrivedAt ?: evalTime.takeIf { tProg.kind == TransitStepKind.Arrived },
                                    rerouting = false,
                                    noNewRoute = null,
                                    routeFitted = false,
                                    fittedTransitId = null,
                                )
                        } else {
                            if (!hasUnreachableTripRun(nowState)) health?.recovered(ServicePart.Routing)
                            state.value =
                                nowState.copy(
                                    rerouting = false,
                                    noNewRoute = RouteStatus.NoRoute(NoRouteReason.NoTransitTrips),
                                )
                        }
                    }

                    TransitPlanAnswer.NoTrips -> {
                        if (!hasUnreachableTripRun(nowState)) health?.recovered(ServicePart.Routing)
                        state.value =
                            nowState.copy(
                                rerouting = false,
                                noNewRoute = if (nowState.guiding) RouteStatus.NoRoute(NoRouteReason.NoTransitTrips) else null,
                            )
                    }

                    TransitPlanAnswer.Unreachable -> {
                        if (nowState.guiding) health?.failed(ServicePart.Routing)
                        state.value =
                            nowState.copy(
                                rerouting = false,
                                noNewRoute = if (nowState.guiding) RouteStatus.Unreachable else null,
                            )
                    }
                }
            }
    }

    private fun maybeAutoReplanTransit(
        current: Directions,
        trip: TransitItinerary,
        progress: TransitProgress,
    ) {
        if (!current.guiding || current.rerouting || current.noNewRoute != null || !progress.missedOrCancelled) return
        val key = "${trip.id}:${progress.legIndex}"
        if (transitAutoReplannedFor == key) return
        transitAutoReplannedFor = key
        replanTransit()
    }

    /** [Directions.arrivedAt] with the user at [progress]: the first time they are at the route's end, now. */
    private fun Directions.arrivedAt(progress: RouteProgress?): Instant? = arrivedAt ?: clock.now().takeIf { progress?.arrived == true }

    /**
     * Whether a new route may be asked for by itself from [position]: not within [REROUTE_SPACING] of
     * the last one asked for (also one dropped as the user came back on the route), and not until the
     * user moved [OFF_ROUTE_METERS] from where it was asked, so a user
     * who stays off a new route (it starts on the nearest road, out of reach of a fix in a park; no
     * server answered) is not asked a route for again and again from the same place; Find a new route
     * asks still.
     */
    private fun mayRerouteFrom(position: GeoPoint): Boolean {
        val (at, mark) = rerouted ?: return true
        return mark.elapsedNow() >= REROUTE_SPACING && metersBetween(at, position) >= OFF_ROUTE_METERS
    }

    /**
     * The user, off the route, asked for a new one from their [position] to the same place: it keeps
     * guiding them once found, from where they are then.
     */
    fun routeAgainFrom(position: GeoPoint) {
        val current = state.value ?: return
        if (!current.guiding) return
        tunnelEstimator.stopEstimation()
        val fresh =
            current.copy(
                position = position,
                realPosition = position,
                realProgress = null,
                positionEstimated = false,
                tunnelEstimated = false,
                waitingAtTunnelEnd = false,
                estimatingOutside = false,
                signalQuietFor = Duration.ZERO,
            )
        val saved = current.savedRoute
        when {
            saved == null -> reroute(fresh)
            saved.targetRoute == null -> resolveSavedRoute(fresh, position)
            saved.reachedLine -> joinSavedRoute(fresh, position, joinAlong = null)
            saved.leadsBackByItself -> joinSavedRoute(fresh, position, saved.joinedAlongMeters)
            else -> resolveSavedRoute(fresh, position)
        }
    }

    /**
     * Inserts [stop] into the upcoming stops during guidance and rebuilds the route from the
     * user's current position, speaking a confirmation once the updated route arrives. When
     * [insertAfterEarlierStops] is false (the default), [stop] becomes the immediate next stop;
     * otherwise it is inserted after any stops already earlier along the route (used when picking
     * a stop near 20:00 hours ahead), comparing against [routeAlongMeters] from the start of
     * [searchedRoute] when it matches the active route, or projecting [stop] onto the active route
     * if it was calculated anew since the search.
     */
    fun addNextStop(
        stop: RouteStop,
        insertAfterEarlierStops: Boolean = false,
        routeAlongMeters: Double? = null,
        searchedRoute: Route? = null,
    ) {
        val current = state.value ?: return
        val baseStops = pendingStops ?: current.stopsAhead
        if (!current.guiding || current.isSavedRoute || current.realPositionAndProgress() == null ||
            current.status !is RouteStatus.Found ||
            baseStops.size >= MAX_ROUTE_STOPS
        ) {
            return
        }
        val baseSources = pendingStopSources ?: (current.reachedStops until current.stops.size).toList()
        val insertIndex =
            if (!insertAfterEarlierStops) {
                0
            } else {
                stopInsertIndexAlong(current, baseStops, stop, routeAlongMeters, searchedRoute)
            }
        val target = baseStops.toMutableList().apply { add(insertIndex, stop) }
        val targetSources = baseSources.toMutableList().apply { add(insertIndex, -1) }
        val baseThrough =
            if (pendingStops != null && pendingThrough != null) {
                pendingThrough!!
            } else {
                remainingThroughPoints(current, baseStops.size)
            }
        val targetThrough = throughPointsOnStopInserted(baseThrough, at = insertIndex)
        val baseBypass =
            if (pendingStops != null && pendingBypass != null) {
                pendingBypass!!
            } else {
                remainingBypassPoints(current, baseStops.size)
            }
        val targetBypass = throughPointsOnStopInserted(baseBypass, at = insertIndex)
        pendingStops = target
        pendingStopSources = targetSources
        pendingThrough = targetThrough
        pendingBypass = targetBypass
        val announcement =
            if (insertIndex == 0) {
                "Added ${stop.name} as your next stop."
            } else {
                "Added ${stop.name} after ${baseStops[insertIndex - 1].name}."
            }
        reroute(
            directions = current,
            targetRemaining = target,
            targetRemainingThrough = targetThrough,
            targetRemainingBypass = targetBypass,
            targetStopSources = targetSources,
            preserveNewlyReached = false,
            announcementText = announcement,
            failureLabel = "Couldn't add ${stop.name}",
            bypassThrottle = true,
            forStopChange = true,
        )
    }

    private fun stopInsertIndexAlong(
        current: Directions,
        baseStops: List<RouteStop>,
        stop: RouteStop,
        routeAlongMeters: Double?,
        searchedRoute: Route?,
    ): Int {
        if (baseStops.isEmpty()) return 0
        val route = (current.status as? RouteStatus.Found)?.route ?: return 0
        if (route.points.size < 2) return 0
        val along = cumulativeMeters(route.points)
        val targetAlong =
            if (routeAlongMeters != null && searchedRoute == route) {
                routeAlongMeters
            } else {
                distanceToPolylineMeters(stop.point, route.points).second
            }
        val legsMatch = pendingStops == null && route.legs.size == current.stops.size + 1
        val legOffset = if (current.guiding) current.reachedStops else 0
        var index = 0
        for (i in baseStops.indices) {
            val stopAlong =
                if (legsMatch) {
                    val endIdx = route.legs.getOrNull(legOffset + i)?.endPointIndex
                    if (endIdx != null && endIdx in along.indices) {
                        along[endIdx]
                    } else {
                        distanceToPolylineMeters(baseStops[i].point, route.points).second
                    }
                } else {
                    distanceToPolylineMeters(baseStops[i].point, route.points).second
                }
            if (stopAlong <= targetAlong) {
                index = i + 1
            } else {
                break
            }
        }
        return index
    }

    /** Skips the immediate next intermediate stop during guidance and rebuilds the route without it. */
    fun skipNextStop() {
        val current = state.value ?: return
        val baseStops = pendingStops ?: current.stopsAhead
        if (!current.guiding || current.isSavedRoute || current.mode == TravelMode.Transit || current.status !is RouteStatus.Found ||
            baseStops.isEmpty() || current.realPositionAndProgress() == null
        ) {
            return
        }
        val baseSources = pendingStopSources ?: (current.reachedStops until current.stops.size).toList()
        val skipped = baseStops.first()
        val target = baseStops.drop(1)
        val targetSources = baseSources.drop(1)
        val baseThrough =
            if (pendingStops != null && pendingThrough != null) {
                pendingThrough!!
            } else {
                remainingThroughPoints(current, baseStops.size)
            }
        val targetThrough = throughPointsOnStopRemoved(baseThrough, at = 0)
        val baseBypass =
            if (pendingStops != null && pendingBypass != null) {
                pendingBypass!!
            } else {
                remainingBypassPoints(current, baseStops.size)
            }
        val targetBypass = throughPointsOnStopRemoved(baseBypass, at = 0)
        pendingStops = target
        pendingStopSources = targetSources
        pendingThrough = targetThrough
        pendingBypass = targetBypass
        reroute(
            directions = current,
            targetRemaining = target,
            targetRemainingThrough = targetThrough,
            targetRemainingBypass = targetBypass,
            targetStopSources = targetSources,
            preserveNewlyReached = false,
            announcementText = "Skipped ${skipped.name}.",
            failureLabel = "Couldn't skip ${skipped.name}",
            bypassThrottle = true,
            forStopChange = true,
        )
    }

    /**
     * Removes the upcoming stop at [aheadIndex] (0 = next stop ahead) during guidance and rebuilds
     * the route from the user's current position.
     */
    fun removeGuidedStop(aheadIndex: Int) {
        val current = state.value ?: return
        val baseStops = pendingStops ?: current.stopsAhead
        if (!current.guiding || current.isSavedRoute || current.mode == TravelMode.Transit || current.status !is RouteStatus.Found ||
            aheadIndex !in baseStops.indices || current.realPositionAndProgress() == null
        ) {
            return
        }
        val baseSources = pendingStopSources ?: (current.reachedStops until current.stops.size).toList()
        val removed = baseStops[aheadIndex]
        val target = baseStops.filterIndexed { i, _ -> i != aheadIndex }
        val targetSources = baseSources.filterIndexed { i, _ -> i != aheadIndex }
        val baseThrough =
            if (pendingStops != null && pendingThrough != null) {
                pendingThrough!!
            } else {
                remainingThroughPoints(current, baseStops.size)
            }
        val targetThrough = throughPointsOnStopRemoved(baseThrough, at = aheadIndex)
        val baseBypass =
            if (pendingStops != null && pendingBypass != null) {
                pendingBypass!!
            } else {
                remainingBypassPoints(current, baseStops.size)
            }
        val targetBypass = throughPointsOnStopRemoved(baseBypass, at = aheadIndex)
        pendingStops = target
        pendingStopSources = targetSources
        pendingThrough = targetThrough
        pendingBypass = targetBypass
        reroute(
            directions = current,
            targetRemaining = target,
            targetRemainingThrough = targetThrough,
            targetRemainingBypass = targetBypass,
            targetStopSources = targetSources,
            preserveNewlyReached = false,
            announcementText = "Removed ${removed.name}.",
            failureLabel = "Couldn't remove ${removed.name}",
            bypassThrottle = true,
            forStopChange = true,
        )
    }

    /**
     * Asks the routing server for extra travel time in seconds for each candidate in [candidates]
     * inserted before a point of the route [DETOUR_REJOIN_METERS] past the farthest of them, or
     * before the next waypoint (the next stop ahead, or the destination) when that is nearer: a long
     * trip's destination is past what the server's matrix measures.
     */
    suspend fun detourSeconds(candidates: List<GeoPoint>): List<Double?> {
        val current = state.value ?: return List(candidates.size) { null }
        val route = (current.status as? RouteStatus.Found)?.route
        val realOrigin = if (current.guiding) current.realPositionAndProgress() else null
        val origin =
            if (current.guiding) {
                realOrigin?.first ?: return List(candidates.size) { null }
            } else {
                route?.points?.firstOrNull()
                    ?: (if (current.reversed) current.place else current.origin)
                    ?: return List(candidates.size) { null }
            }
        val rejoin =
            route?.takeIf { it.points.size >= 2 }?.let {
                val legsMatchStops =
                    it.legs.size == current.stops.size + 1 ||
                        (current.stops.isEmpty() && it.legs.isEmpty())
                if (!legsMatchStops) {
                    null
                } else {
                    val startAlong =
                        if (current.guiding) (realOrigin?.second ?: routeProgress(it, origin)).along else 0.0
                    val currentLeg =
                        if (it.legs.isNotEmpty()) {
                            if (current.guiding) current.reachedStops else 0
                        } else {
                            null
                        }
                    detourRejoinPoint(it, startAlong, candidates, currentLeg)
                }
            }
        val fallbackEnd = if (!current.guiding && current.reversed) (current.origin ?: current.place) else current.place
        val nextTarget = rejoin ?: current.stopsAhead.firstOrNull()?.point ?: fallbackEnd
        return routing.computeDetourSeconds(origin, nextTarget, candidates, current.mode)
    }

    /**
     * As [detourSeconds], measured from [fromAlong] metres along the route instead of from the user:
     * a place near where the route is at 20:00 is hours ahead, past what the server's matrix measures
     * from the user. Each candidate is grouped onto the leg it lies on so an intermediate stop inside
     * the stretch never sends later candidates backwards to that stop.
     */
    suspend fun detourSecondsFrom(
        candidates: List<GeoPoint>,
        fromAlong: Double,
    ): List<Double?> {
        if (candidates.isEmpty()) return emptyList()
        val current = state.value ?: return List(candidates.size) { null }
        val route =
            (current.status as? RouteStatus.Found)?.route?.takeIf {
                it.points.size >= 2 &&
                    // As in detourSeconds: legs that do not match the stops cannot tell where a stop is.
                    (it.legs.size == current.stops.size + 1 || (current.stops.isEmpty() && it.legs.isEmpty()))
            } ?: return List(candidates.size) { null }
        val along = cumulativeMeters(route.points)
        if (route.legs.isEmpty()) {
            val origin = pointAtDistance(route.points, along, fromAlong)
            val rejoin = detourRejoinPoint(route, fromAlong, candidates) ?: route.points.last()
            return routing.computeDetourSeconds(origin, rejoin, candidates, current.mode)
        }
        val legEnds = route.legs.map { it.endPointIndex }
        if (legEnds.any { it !in route.points.indices } || legEnds.zipWithNext().any { (a, b) -> b < a }) {
            return List(candidates.size) { null }
        }
        val searchedUntil = fromAlong + CORRIDOR_LOOKAHEAD_METERS + MAX_CORRIDOR_RADIUS_METERS
        val grouped = LinkedHashMap<Int, MutableList<Pair<Int, GeoPoint>>>()
        for ((index, candidate) in candidates.withIndex()) {
            var bestOff = Double.MAX_VALUE
            var bestAlong = fromAlong
            for (i in 0 until route.points.lastIndex) {
                if (along[i + 1] < fromAlong) continue
                if (along[i] > searchedUntil) break
                val (off, t) = distanceToSegmentMeters(candidate, route.points[i], route.points[i + 1])
                if (off < bestOff) {
                    bestOff = off
                    bestAlong = along[i] + t * (along[i + 1] - along[i])
                }
            }
            val legIdx =
                legEnds
                    .indexOfFirst { endIdx -> endIdx > 0 && along[endIdx] > fromAlong && along[endIdx] >= bestAlong }
                    .takeIf { it >= 0 }
                    ?: legEnds.indexOfLast { endIdx -> endIdx > 0 && along[endIdx] > fromAlong }
            if (legIdx < 0) continue
            grouped.getOrPut(legIdx) { ArrayList() } += index to candidate
        }
        val results = arrayOfNulls<Double>(candidates.size)
        for ((legIdx, entries) in grouped) {
            val legStartAlong = if (legIdx == 0) 0.0 else along[legEnds[legIdx - 1]]
            val legEndIdx = legEnds[legIdx]
            val groupStartAlong = maxOf(fromAlong, legStartAlong)
            if (groupStartAlong >= along[legEndIdx]) continue
            val origin = pointAtDistance(route.points, along, groupStartAlong)
            val legPoints = entries.map { it.second }
            val rejoin = detourRejoinPoint(route, groupStartAlong, legPoints, currentLeg = legIdx) ?: route.points[legEndIdx]
            val detours = routing.computeDetourSeconds(origin, rejoin, legPoints, current.mode)
            for ((i, entry) in entries.withIndex()) {
                results[entry.first] = detours.getOrNull(i)
            }
        }
        return results.toList()
    }

    /**
     * The route stops guiding the user: the place page shows the directions again, the route left
     * where the map is; a new route still asked for is fitted once found, as any other.
     */
    fun endGuidance() {
        val current = state.value ?: return
        if (!current.guiding) return
        voicePrompts.forget()
        clearPendingStopChange()
        tunnelEstimator.reset(keepCarriedSpeed = false)
        resetAcceptedRoadFix()
        transitReplanJob?.cancel()
        transitReplanJob = null
        transitAutoReplannedFor = null
        lastTransitFixAt = null
        transitPlanStart = null
        if (current.isSavedRoute) {
            close()
            return
        }
        if (current.mode == TravelMode.Transit) {
            if (!hasUnreachableTripRun(current)) health?.recovered(ServicePart.Routing)
            state.value =
                current.copy(
                    guiding = false,
                    progress = null,
                    transitProgress = null,
                    transitDestination = null,
                    arrivedAt = null,
                    rerouting = false,
                    noNewRoute = null,
                )
            return
        }
        // A new route still asked for comes as any other route: the card waits for it.
        if (!current.rerouting && current.status != RouteStatus.Unreachable) {
            health?.recovered(ServicePart.Routing)
        }
        if (current.rerouting) {
            tollJob?.cancel()
            tollJob = null
            cameraJob?.cancel()
            cameraJob = null
        }
        val endedStatus = if (current.rerouting) RouteStatus.Finding else current.status
        val endedFound = endedStatus as? RouteStatus.Found
        val activeVehicle = current.vehicle
        val endedWaypoints =
            if (endedFound != null && current.mode == TravelMode.Car) {
                endedFound.askedWaypoints.takeIf { it.size >= 2 }
            } else {
                null
            }
        val keepsAvoided =
            endedFound != null &&
                activeVehicle != null &&
                routeKeepsAvoidedFeature(activeVehicle, endedFound.route, current.tolledCountries)
        val cachedBaseline =
            if (endedFound != null && endedWaypoints != null && activeVehicle?.hasAvoids == true && !keepsAvoided) {
                current.avoidBaselineSeconds ?: avoidBaselineCache[baselineKeyFor(endedWaypoints, activeVehicle, endedFound.server)]
            } else if (keepsAvoided) {
                null
            } else {
                current.avoidBaselineSeconds
            }
        state.value =
            current.copy(
                guiding = false,
                position = if (current.positionEstimated) current.realPosition else current.position,
                progress = null,
                realProgress = null,
                transitProgress = null,
                transitDestination = null,
                arrivedAt = null,
                status = endedStatus,
                routeFitted = current.routeFitted && !current.rerouting,
                rerouting = false,
                noNewRoute = null,
                positionEstimated = false,
                tunnelEstimated = false,
                waitingAtTunnelEnd = false,
                estimatingOutside = false,
                signalQuietFor = Duration.ZERO,
                tollsPending = if (current.rerouting) false else current.tollsPending,
                routeCountries = if (current.rerouting) emptySet() else current.routeCountries,
                tolledCountries = if (current.rerouting) emptySet() else current.tolledCountries,
                nonVignetteTollSteps = if (current.rerouting) null else current.nonVignetteTollSteps,
                avoidBaselineSeconds = cachedBaseline,
                cameras = if (current.rerouting) null else current.cameras,
                cameraWarning = null,
                routeTunnels = if (current.rerouting) RouteTunnels() else current.routeTunnels,
            )
        if (endedFound != null && !current.rerouting && current.mode == TravelMode.Car) {
            launchCameraCheck(endedFound.route)
        }
        if (endedFound != null &&
            endedWaypoints != null &&
            activeVehicle?.hasAvoids == true &&
            cachedBaseline == null &&
            !keepsAvoided
        ) {
            launchAvoidBaseline(endedFound.route, endedFound.server, endedWaypoints, activeVehicle, tollJob)
        }
        if (endedFound != null && !current.rerouting && endedFound.routes.size > 1 && endedFound.alternativeOptions.isEmpty()) {
            launchAlternativeOptions(current.request, current.mode, endedFound.routes, endedFound.selectedIndex, vehicle().sanitized())
        }
    }

    /** Asks again after a failure, between the same points. */
    fun retry() {
        val current = state.value ?: return
        if (current.origin != null) ask(current)
    }

    /** Switches back to the direct route when an automatic LEZ bypass is active. */
    fun useDirectRoute() {
        val current = state.value ?: return
        val bypass = current.emissionBypass ?: return
        if (!bypass.taken) return
        val found = current.status as? RouteStatus.Found ?: return
        if (bypass.directRouteIndex in found.routes.indices && bypass.directRouteIndex != found.selectedIndex) {
            selectAlternative(bypass.directRouteIndex)
            return
        }
        // The direct route is not in found.routes anymore (e.g. after a dragged point or reroute):
        // ask for it cleanly without bypass points while marking userChoseDirect.
        if (current.guiding) {
            reroute(
                directions = current,
                targetRemainingBypass = emptyList(),
                preserveNewlyReached = false,
                bypassThrottle = true,
                switchingToDirect = true,
            )
        } else if (current.origin != null) {
            ask(
                current.copy(
                    bypassPoints = emptyList(),
                    passedBypass = 0,
                    emissionBypass = null,
                    userChoseDirect = true,
                ),
            )
        }
    }

    /** Switches from the blocked direct route to an offered LEZ bypass detour. */
    fun useEmissionBypass() {
        val bypass = state.value?.emissionBypass ?: return
        if (bypass.taken) return
        selectAlternative(bypass.bypassRouteIndex)
    }

    /**
     * Picks the route at [index] among the alternatives returned for the current planned road route,
     * keeping the camera and drawn line state while updating the summary, steps, tolls, and avoid cost.
     */
    fun selectAlternative(index: Int) {
        val current = state.value ?: return
        if (current.guiding || current.mode == TravelMode.Transit) return
        val found = current.status as? RouteStatus.Found ?: return
        if (index !in found.routes.indices || index == found.selectedIndex) return
        val nextRoute = found.routes[index]
        val existingBypass = current.emissionBypass
        val nextBypass =
            when {
                existingBypass == null -> null
                index == existingBypass.directRouteIndex -> existingBypass.copy(taken = false)
                index == existingBypass.bypassRouteIndex -> existingBypass.copy(taken = true)
                else -> null
            }
        val nextBypassPoints =
            if (existingBypass != null && index == existingBypass.bypassRouteIndex) {
                existingBypass.bypassThroughPoints
            } else {
                emptyList()
            }
        val nextUserDirect = existingBypass != null && index == existingBypass.directRouteIndex
        val waypoints =
            current.copy(bypassPoints = nextBypassPoints, passedBypass = 0).routeWaypoints()
                ?: found.askedWaypoints.ifEmpty { return }
        val activeVehicle = current.vehicle ?: activeVehicleFor(current.mode)
        tollJob?.cancel()
        tollJob = null
        baselineJob?.cancel()
        baselineJob = null
        altOptionsJob?.cancel()
        altOptionsJob = null
        val updated =
            applyCarRouteExtras(
                base =
                    current.copy(
                        status =
                            found.copy(
                                route = nextRoute,
                                selectedIndex = index,
                                alternativeOptions = emptyList(),
                                askedWaypoints = waypoints,
                            ),
                        routeFitted = true,
                        shownStep = null,
                        bypassPoints = nextBypassPoints,
                        passedBypass = 0,
                        emissionBypass = nextBypass,
                        userChoseDirect = nextUserDirect,
                    ),
                route = nextRoute,
                server = found.server,
                waypoints = waypoints,
                activeVehicle = activeVehicle,
                allowBaseline = true,
            )
        state.value = updated
        launchAlternativeOptions(updated.request, updated.mode, found.routes, index, vehicle().sanitized())
        launchCarRouteExtras(
            route = nextRoute,
            server = found.server,
            waypoints = waypoints,
            activeVehicle = activeVehicle,
            directions = updated,
            allowBaseline = true,
        )
    }

    private fun launchAlternativeOptions(
        requestId: Int,
        mode: TravelMode,
        routes: List<Route>,
        selectedIndex: Int,
        fullVehicle: VehicleProfile,
    ) {
        altOptionsJob?.cancel()
        if (routes.size <= 1) {
            altOptionsJob = null
            return
        }
        altOptionsJob =
            scope.launch {
                val options =
                    withContext(work) {
                        val (blockedIndices, warningIndices) =
                            if (mode == TravelMode.Car) {
                                val zones = emissionZonesProvider()
                                routeEmissionSets(routes, fullVehicle, zones, nowAtPoint)
                            } else {
                                emptySet<Int>() to emptySet()
                            }
                        buildAlternativeOptions(mode, routes, selectedIndex, blockedIndices, warningIndices)
                    }
                val current = state.value ?: return@launch
                if (current.request != requestId || current.guiding || current.mode != mode) return@launch
                val currentFound = current.status as? RouteStatus.Found ?: return@launch
                if (currentFound.selectedIndex != selectedIndex || currentFound.routes != routes) return@launch
                state.value = current.copy(status = currentFound.copy(alternativeOptions = options))
            }
    }

    private fun routeEmissionSets(
        routes: List<Route>,
        fullVehicle: VehicleProfile,
        zones: List<EmissionZone>,
        nowAtPoint: (GeoPoint) -> kotlinx.datetime.LocalDateTime,
    ): Pair<Set<Int>, Set<Int>> {
        if (zones.isEmpty()) return emptySet<Int>() to emptySet()
        val blocked = LinkedHashSet<Int>(routes.size)
        val withWarnings = LinkedHashSet<Int>(routes.size)
        for (i in routes.indices) {
            val warnings = evaluateRouteEmissionZones(routes[i], fullVehicle, zones, nowAtPoint)
            if (warnings.isNotEmpty()) {
                withWarnings += i
                if (routeHasBlockedEmissionZone(warnings)) blocked += i
            }
        }
        return blocked to withWarnings
    }

    /**
     * The map has fitted [route] (or started to: a fit cut short counts too), so coming back to the
     * map does not fit it again over the user's pan. A route asked for since is still to be fitted.
     */
    fun routeFitted(route: Route) {
        val current = state.value ?: return
        if ((current.status as? RouteStatus.Found)?.route == route) state.value = current.copy(routeFitted = true)
    }

    /**
     * The map has brought the ends of a route that did not come into view ([Directions.endsToFit]),
     * or started to, so coming back to the map does not move it again over the user's pan.
     */
    fun endsFitted() {
        val current = state.value ?: return
        if (current.endsToFit != null) state.value = current.copy(routeFitted = true)
    }

    /**
     * The map has fitted [itinerary] (or started to), so rotating or returning from Settings does not
     * jump back over the user's pan; selecting another trip still fits that one.
     */
    fun transitTripFitted(itinerary: TransitItinerary) {
        val current = state.value ?: return
        if (current.shownTransitLine?.id == itinerary.id) {
            state.value = current.copy(routeFitted = true, fittedTransitId = itinerary.id)
        }
    }

    /** Selects the public transport trip at [index] and marks it to be fitted on the map. */
    fun selectTransitTrip(index: Int) {
        val current = state.value ?: return
        val found = current.status as? RouteStatus.TransitFound ?: return
        if (index !in found.plan.itineraries.indices || index == found.selectedIndex) return
        tripRunRequest?.cancel()
        tripRunRequest = null
        transitAutoReplannedFor = null
        clearRunFailureHealth(current, found)
        val trip = found.plan.itineraries[index]
        val alreadyFitted = current.fittedTransitId == trip.id
        state.value =
            current.copy(
                status = found.copy(selectedIndex = index, tripRun = null),
                routeFitted = alreadyFitted,
                transitFocus = null,
            )
    }

    /** Selects the public transport trip at [index] and opens its detailed trip page. */
    fun openTransitTrip(index: Int) {
        val current = state.value ?: return
        val found = current.status as? RouteStatus.TransitFound ?: return
        if (index !in found.plan.itineraries.indices) return
        tripRunRequest?.cancel()
        tripRunRequest = null
        clearRunFailureHealth(current, found)
        val trip = found.plan.itineraries[index]
        val alreadyFitted = current.fittedTransitId == trip.id
        state.value =
            current.copy(
                status = found.copy(selectedIndex = index, tripPageOpen = true, tripRun = null),
                routeFitted = alreadyFitted,
                transitFocus = null,
            )
    }

    /** Closes the detailed trip page back to the trip list, keeping the selected trip. */
    fun closeTransitTrip() {
        val current = state.value ?: return
        val found = current.status as? RouteStatus.TransitFound ?: return
        tripRunRequest?.cancel()
        tripRunRequest = null
        clearRunFailureHealth(current, found)
        val selected = found.selectedTrip
        state.value =
            current.copy(
                status = found.copy(tripPageOpen = false, tripRun = null),
                routeFitted = selected != null && current.fittedTransitId == selected.id,
                transitFocus = null,
            )
    }

    /** Opens and loads the full run of [leg]'s train or line via `/api/v5/trip`. */
    fun openTransitLegRun(leg: TransitLeg) {
        val transitClient = transit ?: return
        val current = state.value ?: return
        val found = current.status as? RouteStatus.TransitFound ?: return
        val tripId = leg.tripId?.trim()?.takeIf { it.isNotEmpty() } ?: return
        tripRunRequest?.cancel()
        val expectedOpening = current.opening
        val expectedRequest = current.request
        state.value =
            current.copy(
                status = found.copy(tripPageOpen = true, tripRun = TransitRunState.Loading(leg, tripId)),
                transitFocus = null,
            )
        tripRunRequest =
            scope.launch {
                val answer = transitClient.trip(tripId, found.plan.server)
                val now = state.value ?: return@launch
                if (now.opening != expectedOpening || now.request != expectedRequest) return@launch
                val nowFound = now.status as? RouteStatus.TransitFound ?: return@launch
                val currentRun = nowFound.tripRun
                if (currentRun?.tripId != tripId) return@launch
                when (answer) {
                    is TransitTripRunAnswer.Found -> {
                        lastTransitAnswerMark = timeSource.markNow()
                        health?.recovered(ServicePart.Routing)
                        state.value =
                            now.copy(
                                status = nowFound.copy(tripRun = TransitRunState.Found(leg, tripId, answer.run)),
                                routeFitted = now.fittedTransitId == answer.run.itinerary.id,
                            )
                    }

                    TransitTripRunAnswer.NotFound -> {
                        health?.recovered(ServicePart.Routing)
                        state.value =
                            now.copy(
                                status = nowFound.copy(tripRun = TransitRunState.Failed(leg, tripId, notFound = true)),
                            )
                    }

                    TransitTripRunAnswer.Unreachable -> {
                        health?.failed(ServicePart.Routing)
                        state.value =
                            now.copy(
                                status = nowFound.copy(tripRun = TransitRunState.Failed(leg, tripId, notFound = false)),
                            )
                    }
                }
            }
    }

    /** Closes the full vehicle run view back to the trip page. */
    fun closeTransitRun() {
        val current = state.value ?: return
        val found = current.status as? RouteStatus.TransitFound ?: return
        if (found.tripRun == null) return
        tripRunRequest?.cancel()
        tripRunRequest = null
        clearRunFailureHealth(current, found)
        val selected = found.selectedTrip
        state.value =
            current.copy(
                status = found.copy(tripRun = null),
                routeFitted = selected != null && current.fittedTransitId == selected.id,
                transitFocus = null,
            )
    }

    private fun clearRunFailureHealth(
        current: Directions,
        found: RouteStatus.TransitFound,
    ) {
        if (found.tripRun != null && current.noNewRoute != RouteStatus.Unreachable) {
            health?.recovered(ServicePart.Routing)
        }
    }

    private fun hasUnreachableTripRun(directions: Directions): Boolean =
        (directions.status as? RouteStatus.TransitFound)?.tripRun?.let {
            it is TransitRunState.Failed && !it.notFound
        } == true

    /** Moves the map to [stop] from the transit trip page or full run view. */
    fun focusTransitStop(stop: TransitStopPoint) {
        val point = stop.point ?: return
        val current = state.value ?: return
        if (current.status !is RouteStatus.TransitFound) return
        transitFocusTaps += 1
        state.value = current.copy(transitFocus = TransitMapFocus.Stop(point, stop.name, transitFocusTaps))
    }

    /** Fits the map to [leg] from the transit trip page. */
    fun focusTransitLeg(leg: TransitLeg) {
        val bounds = leg.boundingBox() ?: return
        val current = state.value ?: return
        if (current.status !is RouteStatus.TransitFound) return
        transitFocusTaps += 1
        val fallback = leg.from.point ?: leg.points.firstOrNull()
        state.value = current.copy(transitFocus = TransitMapFocus.Leg(bounds, fallback, transitFocusTaps))
    }

    /** Records that the map handled the focus move for [tapCount]. */
    fun mapMovedToTransitFocus(tapCount: Int) {
        val current = state.value ?: return
        if (current.transitFocus?.tapCount == tapCount) {
            state.value = current.copy(transitFocusMovedForTap = tapCount)
        }
    }

    /** Updates Depart at / Arrive by time for Transit and re-plans if Transit is open. */
    fun setTransitTime(choice: TransitTimeChoice) {
        val current = state.value ?: return
        if (current.transitTime == choice &&
            (current.mode != TravelMode.Transit || current.status is RouteStatus.TransitFound || current.status == RouteStatus.Finding)
        ) {
            return
        }
        val updated = current.copy(transitTime = choice)
        if (updated.mode == TravelMode.Transit && updated.origin != null) {
            ask(updated)
        } else {
            state.value = updated
        }
    }

    /** Loads earlier public transport connections via [TransitPlan.previousCursor]. */
    fun loadEarlierTransit() = pageTransit(earlier = true)

    /** Loads later public transport connections via [TransitPlan.nextCursor]. */
    fun loadLaterTransit() = pageTransit(earlier = false)

    private fun pageTransit(earlier: Boolean) {
        val transitClient = transit ?: return
        val current = state.value ?: return
        val origin = current.origin ?: return
        val found = current.status as? RouteStatus.TransitFound ?: return
        if (current.mode != TravelMode.Transit) return
        if ((earlier && found.loadingEarlier) || (!earlier && found.loadingLater)) return
        val cursor = if (earlier) found.plan.previousCursor else found.plan.nextCursor
        if (cursor == null) return
        val selectedId = found.selectedTrip?.id
        val (from, to) = if (current.reversed) current.place to origin else origin to current.place
        pagingRequest?.cancel()
        state.value =
            current.copy(
                status =
                    found.copy(
                        loadingEarlier = earlier,
                        loadingLater = !earlier,
                        pagingError = false,
                    ),
            )
        val expectedOpening = current.opening
        val expectedRequest = current.request
        pagingRequest =
            scope.launch {
                val answer = transitClient.plan(from, to, current.transitTime, cursor)
                val now = state.value ?: return@launch
                if (now.opening != expectedOpening || now.request != expectedRequest) return@launch
                val nowFound = now.status as? RouteStatus.TransitFound ?: return@launch
                when (answer) {
                    is TransitPlanAnswer.Found -> {
                        lastTransitAnswerMark = timeSource.markNow()
                        val merged = mergeTransitPlans(nowFound.plan, answer.plan, earlier = earlier)
                        val keptIndex =
                            selectedId?.let { id -> merged.itineraries.indexOfFirst { it.id == id }.takeIf { it >= 0 } }
                                ?: nowFound.selectedIndex.coerceIn(0, (merged.itineraries.size - 1).coerceAtLeast(0))
                        state.value =
                            now.copy(
                                status =
                                    nowFound.copy(
                                        plan = merged,
                                        selectedIndex = keptIndex,
                                        loadingEarlier = false,
                                        loadingLater = false,
                                        pagingError = false,
                                    ),
                            )
                    }

                    TransitPlanAnswer.NoTrips -> {
                        state.value =
                            now.copy(
                                status =
                                    nowFound.copy(
                                        plan =
                                            if (earlier) {
                                                nowFound.plan.copy(previousCursor = null)
                                            } else {
                                                nowFound.plan.copy(nextCursor = null)
                                            },
                                        loadingEarlier = false,
                                        loadingLater = false,
                                    ),
                            )
                    }

                    TransitPlanAnswer.Unreachable -> {
                        state.value =
                            now.copy(
                                status =
                                    nowFound.copy(
                                        loadingEarlier = false,
                                        loadingLater = false,
                                        pagingError = true,
                                    ),
                            )
                    }
                }
            }
    }

    private fun cancelJobs() {
        request?.cancel()
        request = null
        tollJob?.cancel()
        tollJob = null
        baselineJob?.cancel()
        baselineJob = null
        altOptionsJob?.cancel()
        altOptionsJob = null
        lezJob?.cancel()
        lezJob = null
        cameraJob?.cancel()
        cameraJob = null
        pagingRequest?.cancel()
        pagingRequest = null
        tripRunRequest?.cancel()
        tripRunRequest = null
        transitReplanJob?.cancel()
        transitReplanJob = null
        transitAutoReplannedFor = null
        lastTransitFixAt = null
        transitPlanStart = null
        lastTransitAnswerMark = null
        locating?.cancel()
        locating = null
        clearPendingStopChange()
    }

    /** Closes the directions (the place closed, or the user closed them). */
    fun close() {
        cancelJobs()
        tollGeoCache.clear()
        tunnelEstimator.reset(keepCarriedSpeed = false)
        resetAcceptedRoadFix()
        asking = null
        savedTrackLines = emptyList()
        savedLocator = null
        savedWhyMissing = null
        state.value = null
        health?.recovered(ServicePart.Routing)
    }

    private fun retryMissing(): Boolean {
        val current = state.value ?: return false
        if (current.savedRoute != null &&
            current.guiding &&
            current.noNewRoute != RouteStatus.Unreachable &&
            (current.status == RouteStatus.Unreachable || current.savedRoute.lineOnly)
        ) {
            val pos = current.position ?: return false
            resolveSavedRoute(current.copy(position = pos), pos)
            return true
        }
        if (current.status == RouteStatus.Unreachable && current.origin != null) {
            ask(current)
            return true
        }
        if (current.noNewRoute == RouteStatus.Unreachable) {
            if (current.mode == TravelMode.Transit && transit != null) {
                replanTransit()
                return true
            }
            val position = current.realPosition ?: current.position
            if (current.guiding && position != null) {
                if (current.savedRoute != null) {
                    routeAgainFrom(position)
                    return true
                }
                tunnelEstimator.stopEstimation()
                val route = (current.status as? RouteStatus.Found)?.route
                val restoredProgress =
                    current.realProgress
                        ?: route?.takeIf { it.points.size >= 2 }?.let { routeProgress(it, position, accuracyMeters = accuracy) }
                        ?: current.progress
                reroute(
                    current.copy(
                        position = position,
                        realPosition = position,
                        progress = restoredProgress,
                        realProgress = restoredProgress,
                        positionEstimated = false,
                        tunnelEstimated = false,
                        waitingAtTunnelEnd = false,
                        estimatingOutside = false,
                        signalQuietFor = Duration.ZERO,
                    ),
                )
                return true
            }
        }
        val tripRun = (current.status as? RouteStatus.TransitFound)?.tripRun
        if (tripRun is TransitRunState.Failed && !tripRun.notFound && transit != null) {
            openTransitLegRun(tripRun.leg)
            return true
        }
        return false
    }

    private fun set(directions: Directions) {
        cancelJobs()
        asking = null
        state.value = directions
        if (directions.status != RouteStatus.Unreachable) health?.recovered(ServicePart.Routing)
    }

    /** Re-asks an open Car route when routing options change, or re-evaluates LEZs locally when only emissions/stickers/fuel change. */
    fun onVehicleChanged(next: VehicleProfile) {
        vehicleSizeFlow.value = VehicleSize.of(next.lengthMeters, next.heightMeters)
        vehicleFuelFlow.value = next.fuelKey()
        val current = state.value ?: return
        if (current.mode != TravelMode.Car || current.origin == null) return
        val expected = next.routingOnly().takeIf { it.hasRoutingOptions }
        if (!current.guiding && current.vehicle != expected) {
            ask(current)
            return
        }
        val found = current.status as? RouteStatus.Found ?: return
        val sanitized = next.sanitized()
        if (!current.guiding) {
            lezJob?.cancel()
            lezJob =
                scope.launch {
                    val directRoute = found.routes.firstOrNull() ?: found.route
                    val (directWarnings, selectedWarnings) =
                        withContext(work) {
                            val zones = emissionZonesProvider()
                            val dWarn = evaluateRouteEmissionZones(directRoute, sanitized, zones, nowAtPoint)
                            val sWarn =
                                if (found.route == directRoute) {
                                    dWarn
                                } else {
                                    evaluateRouteEmissionZones(found.route, sanitized, zones, nowAtPoint)
                                }
                            dWarn to sWarn
                        }
                    val latest = state.value ?: return@launch
                    if (latest.request != current.request || latest.guiding || latest.mode != TravelMode.Car) return@launch
                    val latestFound = latest.status as? RouteStatus.Found ?: return@launch
                    val hasDetachedBypass =
                        latest.bypassPoints.isNotEmpty() &&
                            (latest.emissionBypass?.directRouteIndex !in latestFound.routes.indices || latestFound.routes.size <= 1)
                    if (latest.emissionBypass != null && hasDetachedBypass) {
                        if (latest.throughPoints.isEmpty()) {
                            ask(
                                latest.copy(
                                    bypassPoints = emptyList(),
                                    passedBypass = 0,
                                    emissionBypass = null,
                                    userChoseDirect = false,
                                ),
                            )
                            return@launch
                        }
                        val directWaypoints = latest.copy(bypassPoints = emptyList(), passedBypass = 0).routeWaypoints()
                        if (directWaypoints != null) {
                            val activeVehicle = latest.vehicle ?: activeVehicleFor(latest.mode)
                            val directAnswer = routeWithVehicle(directWaypoints, TravelMode.Car, activeVehicle)
                            val candRoute = (directAnswer as? RouteAnswer.Found)?.route
                            if (candRoute != null) {
                                val candWarnings =
                                    withContext(work) {
                                        val zones = emissionZonesProvider()
                                        evaluateRouteEmissionZones(candRoute, sanitized, zones, nowAtPoint)
                                    }
                                val afterCand = state.value ?: return@launch
                                if (afterCand.request != current.request || afterCand.guiding || afterCand.mode != TravelMode.Car) {
                                    return@launch
                                }
                                val afterFound = afterCand.status as? RouteStatus.Found ?: return@launch
                                if (!routeHasBlockedEmissionZone(candWarnings)) {
                                    val updated =
                                        applyCarRouteExtras(
                                            base =
                                                afterCand.copy(
                                                    status =
                                                        afterFound.copy(
                                                            route = candRoute,
                                                            routes = listOf(candRoute),
                                                            selectedIndex = 0,
                                                            alternativeOptions = emptyList(),
                                                            askedWaypoints = directWaypoints,
                                                        ),
                                                    bypassPoints = emptyList(),
                                                    passedBypass = 0,
                                                    emissionBypass = null,
                                                    userChoseDirect = false,
                                                    shownStep = null,
                                                ),
                                            route = candRoute,
                                            server = afterFound.server,
                                            waypoints = directWaypoints,
                                            activeVehicle = activeVehicle,
                                            allowBaseline = true,
                                            precomputedEmissionZones = candWarnings,
                                        )
                                    state.value = updated
                                    launchCarRouteExtras(
                                        route = candRoute,
                                        server = afterFound.server,
                                        waypoints = directWaypoints,
                                        activeVehicle = activeVehicle,
                                        directions = updated,
                                        allowBaseline = true,
                                        skipEmissionZoneLaunch = true,
                                    )
                                    return@launch
                                }
                                val offered = listOf(candRoute, afterFound.route)
                                val offeredBypass =
                                    RouteEmissionBypass(
                                        avoidedZoneNames =
                                            avoidedBlockedZoneNames(candWarnings, selectedWarnings)
                                                .ifEmpty { afterCand.emissionBypass?.avoidedZoneNames.orEmpty() },
                                        extraSeconds = (afterFound.route.seconds - candRoute.seconds).coerceAtLeast(0.0),
                                        taken = true,
                                        directRouteIndex = 0,
                                        bypassRouteIndex = 1,
                                        bypassThroughPoints = afterCand.bypassPoints.drop(afterCand.passedBypass),
                                    )
                                val offeredBlocked =
                                    setOf(0, 1).filterTo(HashSet()) {
                                        it == 0 ||
                                            routeHasBlockedEmissionZone(selectedWarnings)
                                    }
                                val offeredWarn =
                                    setOf(0, 1).filterTo(HashSet()) { (if (it == 0) candWarnings else selectedWarnings).isNotEmpty() }
                                val options = buildAlternativeOptions(TravelMode.Car, offered, 1, offeredBlocked, offeredWarn)
                                state.value =
                                    afterCand.copy(
                                        status =
                                            afterFound.copy(
                                                routes = offered,
                                                selectedIndex = 1,
                                                alternativeOptions = options,
                                            ),
                                        emissionBypass = offeredBypass,
                                        emissionZones = selectedWarnings,
                                    )
                                return@launch
                            }
                        }
                        state.value = latest.copy(emissionZones = selectedWarnings)
                        return@launch
                    }
                    val directClear = !routeHasBlockedEmissionZone(directWarnings)
                    if (latest.emissionBypass != null && directClear) {
                        val directWaypoints =
                            latest.copy(bypassPoints = emptyList(), passedBypass = 0).routeWaypoints()
                                ?: latestFound.askedWaypoints
                        val activeVehicle = latest.vehicle ?: activeVehicleFor(latest.mode)
                        val updated =
                            applyCarRouteExtras(
                                base =
                                    latest.copy(
                                        status =
                                            latestFound.copy(
                                                route = directRoute,
                                                selectedIndex = 0,
                                                alternativeOptions = emptyList(),
                                                askedWaypoints = directWaypoints,
                                            ),
                                        bypassPoints = emptyList(),
                                        passedBypass = 0,
                                        emissionBypass = null,
                                        userChoseDirect = false,
                                        shownStep = null,
                                    ),
                                route = directRoute,
                                server = latestFound.server,
                                waypoints = directWaypoints,
                                activeVehicle = activeVehicle,
                                allowBaseline = true,
                                precomputedEmissionZones = directWarnings,
                            )
                        state.value = updated
                        if (latestFound.routes.size > 1) {
                            launchAlternativeOptions(updated.request, updated.mode, latestFound.routes, 0, sanitized)
                        }
                        launchCarRouteExtras(
                            route = directRoute,
                            server = latestFound.server,
                            waypoints = directWaypoints,
                            activeVehicle = activeVehicle,
                            directions = updated,
                            allowBaseline = true,
                            skipEmissionZoneLaunch = true,
                        )
                        return@launch
                    }
                    if ((latest.emissionBypass == null || routeHasBlockedEmissionZone(selectedWarnings)) &&
                        !latest.userChoseDirect &&
                        latest.throughPoints.isEmpty() &&
                        !directClear
                    ) {
                        val baseWaypoints =
                            latest.copy(bypassPoints = emptyList(), passedBypass = 0).routeWaypoints()
                                ?: latestFound.askedWaypoints
                        if (canBypassBlockedZones(baseWaypoints, blockedZoneDetails(directWarnings))) {
                            ask(
                                latest.copy(
                                    bypassPoints = emptyList(),
                                    passedBypass = 0,
                                    emissionBypass = null,
                                    userChoseDirect = false,
                                ),
                            )
                            return@launch
                        }
                    }
                    state.value = latest.copy(emissionZones = selectedWarnings)
                    if (latestFound.routes.size > 1) {
                        launchAlternativeOptions(latest.request, latest.mode, latestFound.routes, latestFound.selectedIndex, sanitized)
                    }
                }
            return
        }
        launchEmissionZoneCheck(found.route, sanitized)
        if (found.routes.size > 1) {
            launchAlternativeOptions(current.request, current.mode, found.routes, found.selectedIndex, sanitized)
        }
    }

    /** Re-evaluates fixed enforcement cameras on an open Car route when Local rules change. */
    fun onCameraRulesChanged(followCountryRules: Boolean) {
        val current = state.value ?: return
        if (current.mode != TravelMode.Car || current.savedRoute?.lineOnly == true) return
        val found = current.status as? RouteStatus.Found ?: return
        if (camerasFor == found.route && camerasForRule == followCountryRules && current.cameras != null) return
        camerasFor = null
        camerasForRule = null
        state.value = current.copy(cameras = null, cameraWarning = null)
        launchCameraCheck(found.route, followCountryRules)
    }

    /** Updates the active guidance camera warning when Settings → Map → Camera warnings changes. */
    fun onCameraWarningsChanged(enabled: Boolean) {
        val current = state.value ?: return
        if (!current.guiding || current.mode != TravelMode.Car) return
        val route = (current.status as? RouteStatus.Found)?.route ?: return
        state.value =
            current.copy(
                cameraWarning = if (enabled) computeCameraWarning(current, route, current.progress, enabled = true) else null,
            )
    }

    private fun activeVehicleFor(mode: TravelMode): VehicleProfile? =
        if (mode == TravelMode.Car) vehicle().routingOnly().takeIf { it.hasRoutingOptions } else null

    private fun ask(
        directions: Directions,
        preserveRouteFit: Boolean = false,
    ) {
        val remainingStops = directions.stops.drop(directions.reachedStops)
        val remainingThrough = remainingThroughPoints(directions, remainingStops.size)
        val waypoints =
            directions
                .copy(
                    stops = remainingStops,
                    reachedStops = 0,
                    throughPoints = remainingThrough,
                    passedThrough = 0,
                    bypassPoints = emptyList(),
                    passedBypass = 0,
                ).routeWaypoints() ?: return
        val activeVehicle = activeVehicleFor(directions.mode)
        cancelJobs()
        tollGeoCache.clear()
        // A step tapped on the route before is not one of the next route's.
        val asked =
            directions.copy(
                status = RouteStatus.Finding,
                routeFitted = preserveRouteFit,
                fittedTransitId = null,
                shownStep = null,
                transitFocus = null,
                request = ++requests,
                vehicle = activeVehicle,
                tollsPending = false,
                routeCountries = emptySet(),
                tolledCountries = emptySet(),
                nonVignetteTollSteps = null,
                avoidBaselineSeconds = null,
                emissionZones = emptyList(),
                cameras = null,
                cameraWarning = null,
                routeTunnels = RouteTunnels(),
                bypassPoints = emptyList(),
                passedBypass = 0,
                emissionBypass = null,
            )
        state.value = asked
        asking = asked
        request =
            scope.launch {
                val origin = asked.origin ?: return@launch
                if (asked.mode == TravelMode.Transit) {
                    val (from, to) = if (asked.reversed) asked.place to origin else origin to asked.place
                    val transitClient = transit
                    val transitAnswer = transitClient?.plan(from, to, asked.transitTime, null)
                    val now = state.value
                    if (asking !== asked || now == null) return@launch
                    val status =
                        if (transitAnswer == null) {
                            health?.recovered(ServicePart.Routing)
                            RouteStatus.NoRoute(NoRouteReason.NoTransitTrips)
                        } else {
                            transitStatusOf(transitAnswer)
                        }
                    state.value = now.copy(status = status)
                } else {
                    val answer = routeWithAlternatives(waypoints, asked.mode, activeVehicle)
                    if (asking !== asked || state.value == null) return@launch
                    val rawStatus = statusOf(answer, waypoints = waypoints)
                    var evaluatedVehicle: VehicleProfile? = null
                    var precomputedZones: List<RouteEmissionZoneWarning>? = null
                    var resolvedBypass: RouteEmissionBypass? = null
                    var resolvedBypassPoints: List<RouteThroughPoint> = emptyList()
                    val status =
                        if (rawStatus is RouteStatus.Found) {
                            val fullVehicle = vehicle().sanitized()
                            evaluatedVehicle = fullVehicle
                            val outcome =
                                resolveAlternativesAndZones(
                                    mode = asked.mode,
                                    rawStatus = rawStatus,
                                    waypoints = waypoints,
                                    stopsCount = remainingStops.size,
                                    fullVehicle = fullVehicle,
                                    activeVehicle = activeVehicle,
                                    allowAutoTake = !asked.userChoseDirect,
                                    allowThroughSearch = !asked.userChoseDirect && remainingThrough.isEmpty(),
                                )
                            precomputedZones = outcome.selectedWarnings
                            resolvedBypass = outcome.bypass
                            resolvedBypassPoints = outcome.bypassPoints
                            outcome.status
                        } else {
                            rawStatus
                        }
                    val now = state.value
                    if (asking !== asked || now == null) return@launch
                    if (status is RouteStatus.Found) {
                        val latestVehicle = vehicle().sanitized()
                        val vehicleChangedMeanwhile = evaluatedVehicle != null && latestVehicle != evaluatedVehicle
                        if (vehicleChangedMeanwhile && asked.mode == TravelMode.Car && now.origin != null) {
                            ask(now, preserveRouteFit = preserveRouteFit)
                            return@launch
                        }
                        val snappedThrough = snapThroughPointsToRoute(status.route, remainingThrough, remainingStops.size)
                        val finalWaypoints =
                            now
                                .copy(
                                    stops = remainingStops,
                                    reachedStops = 0,
                                    throughPoints = snappedThrough,
                                    passedThrough = 0,
                                    bypassPoints = resolvedBypassPoints,
                                    passedBypass = 0,
                                ).routeWaypoints() ?: waypoints
                        val finalStatus = status.copy(askedWaypoints = finalWaypoints)
                        val updated =
                            applyCarRouteExtras(
                                base =
                                    now.copy(
                                        status = finalStatus,
                                        stops = remainingStops,
                                        reachedStops = 0,
                                        throughPoints = snappedThrough,
                                        passedThrough = 0,
                                        bypassPoints = resolvedBypassPoints,
                                        passedBypass = 0,
                                        emissionBypass = resolvedBypass,
                                    ),
                                route = finalStatus.route,
                                server = finalStatus.server,
                                waypoints = finalWaypoints,
                                activeVehicle = activeVehicle,
                                allowBaseline = true,
                                precomputedEmissionZones = precomputedZones,
                            )
                        state.value = updated
                        launchCarRouteExtras(
                            route = finalStatus.route,
                            server = finalStatus.server,
                            waypoints = finalWaypoints,
                            activeVehicle = activeVehicle,
                            directions = updated,
                            allowBaseline = true,
                            skipEmissionZoneLaunch = precomputedZones != null && !vehicleChangedMeanwhile,
                        )
                        if (vehicleChangedMeanwhile && finalStatus.routes.size > 1) {
                            launchAlternativeOptions(
                                updated.request,
                                updated.mode,
                                finalStatus.routes,
                                finalStatus.selectedIndex,
                                latestVehicle,
                            )
                        }
                    } else {
                        state.value = now.copy(status = status)
                    }
                }
            }
    }

    private data class ResolvedRouteAlternatives(
        val status: RouteStatus.Found,
        val selectedWarnings: List<RouteEmissionZoneWarning>?,
        val bypass: RouteEmissionBypass? = null,
        val bypassPoints: List<RouteThroughPoint> = emptyList(),
    )

    private suspend fun resolveAlternativesAndZones(
        mode: TravelMode,
        rawStatus: RouteStatus.Found,
        waypoints: List<RouteWaypoint>,
        stopsCount: Int,
        fullVehicle: VehicleProfile,
        activeVehicle: VehicleProfile?,
        allowAutoTake: Boolean,
        allowThroughSearch: Boolean,
    ): ResolvedRouteAlternatives {
        if (mode != TravelMode.Car) {
            if (rawStatus.routes.size <= 1) return ResolvedRouteAlternatives(rawStatus, null)
            val options = withContext(work) { buildAlternativeOptions(mode, rawStatus.routes, rawStatus.selectedIndex) }
            return ResolvedRouteAlternatives(rawStatus.copy(alternativeOptions = options), null)
        }
        if (rawStatus.routes.size <= 1 && (!allowThroughSearch || !fullVehicle.canBeBlockedByEmissionZone())) {
            return ResolvedRouteAlternatives(rawStatus, null)
        }
        val zones = withContext(work) { emissionZonesProvider() }
        if (zones.isEmpty() && rawStatus.routes.size <= 1) {
            return ResolvedRouteAlternatives(rawStatus, emptyList())
        }
        val result =
            resolveCarEmissionBypass(
                directRoute = rawStatus.route,
                returnedAlternatives = rawStatus.routes.drop(1),
                waypoints = waypoints,
                stopsCount = stopsCount,
                vehicle = fullVehicle,
                zones = zones,
                nowAtPoint = nowAtPoint,
                allowAutoTake = allowAutoTake,
                allowThroughSearch = allowThroughSearch,
                queryBypassRoute = { candWaypoints ->
                    val candAnswer = routeWithVehicle(candWaypoints, TravelMode.Car, activeVehicle)
                    (candAnswer as? RouteAnswer.Found)?.route
                },
            )
        val nextStatus =
            rawStatus.copy(
                route = result.routes[result.selectedIndex],
                routes = result.routes,
                selectedIndex = result.selectedIndex,
                alternativeOptions = result.alternativeOptions,
            )
        return ResolvedRouteAlternatives(
            status = nextStatus,
            selectedWarnings = result.selectedWarnings,
            bypass = result.bypass,
            bypassPoints = result.bypassPoints,
        )
    }

    private fun baselineKeyFor(
        waypoints: List<RouteWaypoint>,
        activeVehicle: VehicleProfile?,
        server: String,
    ): BaselineKey = BaselineKey(waypoints, activeVehicle?.withoutAvoidsForRouting() ?: VehicleProfile.Default, server)

    private fun tollGeoKeyFor(
        request: Int,
        route: Route,
        server: String,
        activeVehicle: VehicleProfile?,
    ): TollGeoKey =
        TollGeoKey(
            request = request,
            points = route.points,
            server = server,
            heavy = (activeVehicle?.weightTonnes ?: 0.0) > HEAVY_TONNES_THRESHOLD,
        )

    private fun cacheTollGeo(
        key: TollGeoKey,
        tollGeo: RouteTollGeo,
    ) {
        tollGeoCache.remove(key)
        tollGeoCache[key] = tollGeo
        while (tollGeoCache.size > MAX_TOLL_GEO_CACHE_ENTRIES) {
            val eldest = tollGeoCache.keys.firstOrNull() ?: break
            tollGeoCache.remove(eldest)
        }
    }

    private fun cacheAvoidBaseline(
        key: BaselineKey,
        seconds: Double,
    ) {
        if (!seconds.isFinite() || seconds < 0.0) return
        avoidBaselineCache.remove(key)
        avoidBaselineCache[key] = seconds
        while (avoidBaselineCache.size > MAX_AVOID_BASELINE_CACHE_ENTRIES) {
            val eldest = avoidBaselineCache.keys.firstOrNull() ?: break
            avoidBaselineCache.remove(eldest)
        }
    }

    private fun tunnelCacheKeyFor(
        mode: TravelMode,
        route: Route,
        server: String,
    ): RouteTunnelsKey = RouteTunnelsKey(mode, route.points, server)

    private fun cacheRouteTunnels(
        key: RouteTunnelsKey,
        tunnels: RouteTunnels,
    ) {
        routeTunnelsCache.remove(key)
        routeTunnelsCache[key] = tunnels
        while (routeTunnelsCache.size > MAX_TOLL_GEO_CACHE_ENTRIES) {
            val eldest = routeTunnelsCache.keys.firstOrNull() ?: break
            routeTunnelsCache.remove(eldest)
        }
    }

    private fun applyCarRouteExtras(
        base: Directions,
        route: Route,
        server: String,
        waypoints: List<RouteWaypoint>,
        activeVehicle: VehicleProfile?,
        allowBaseline: Boolean,
        precomputedEmissionZones: List<RouteEmissionZoneWarning>? = null,
    ): Directions {
        val cachedTunnels =
            if (!base.isSavedRoute && base.mode != TravelMode.Transit && routing is TollTraceRouting) {
                routeTunnelsCache[tunnelCacheKeyFor(base.mode, route, server)]
            } else {
                null
            }
        if (base.mode != TravelMode.Car) {
            return base.copy(
                tollsPending = false,
                routeCountries = emptySet(),
                tolledCountries = emptySet(),
                nonVignetteTollSteps = null,
                avoidBaselineSeconds = null,
                emissionZones = emptyList(),
                cameras = null,
                routeTunnels = cachedTunnels ?: RouteTunnels(),
            )
        }
        val needsTrace = shouldTraceTolls(TravelMode.Car, activeVehicle, route) && routing is TollTraceRouting
        val cachedTollGeo = if (needsTrace) tollGeoCache[tollGeoKeyFor(base.request, route, server, activeVehicle)] else null
        val key = baselineKeyFor(waypoints, activeVehicle, server)
        val hasAvoids = activeVehicle?.hasAvoids == true
        val keepsAvoided = activeVehicle != null && routeKeepsAvoidedFeature(activeVehicle, route)
        val isPrimaryRoute = (base.status as? RouteStatus.Found)?.selectedIndex == 0
        val cachedBaseline =
            when {
                !hasAvoids -> {
                    if (!base.guiding && isPrimaryRoute) cacheAvoidBaseline(key, route.seconds)
                    null
                }

                !allowBaseline || keepsAvoided -> {
                    null
                }

                else -> {
                    avoidBaselineCache[key]
                }
            }
        val keptCameras =
            base.cameras.takeIf {
                base.mode == TravelMode.Car &&
                    (base.status as? RouteStatus.Found)?.route == route &&
                    camerasFor == route &&
                    camerasForRule == cameraRulesByCountry()
            }
        val tunnels = cachedTunnels ?: RouteTunnels()
        return base.copy(
            tollsPending = needsTrace && cachedTollGeo == null,
            routeCountries = cachedTollGeo?.routeCountries ?: emptySet(),
            tolledCountries = cachedTollGeo?.tolledCountries ?: emptySet(),
            nonVignetteTollSteps = cachedTollGeo?.nonVignetteTollSteps,
            avoidBaselineSeconds = cachedBaseline,
            emissionZones = precomputedEmissionZones ?: emptyList(),
            cameras = keptCameras,
            cameraWarning = computeCameraWarning(base, route, base.progress, cameras = keptCameras, routeTunnels = tunnels),
            routeTunnels = tunnels,
        )
    }

    private fun launchCarRouteExtras(
        route: Route,
        server: String,
        waypoints: List<RouteWaypoint>,
        activeVehicle: VehicleProfile?,
        directions: Directions,
        allowBaseline: Boolean,
        skipEmissionZoneLaunch: Boolean = false,
    ) {
        if (directions.mode == TravelMode.Transit) {
            tollJob?.cancel()
            tollJob = null
            baselineJob?.cancel()
            baselineJob = null
            lezJob?.cancel()
            lezJob = null
            cameraJob?.cancel()
            cameraJob = null
            return
        }
        val traceClient = routing as? TollTraceRouting
        val hasCachedTunnels = routeTunnelsCache.containsKey(tunnelCacheKeyFor(directions.mode, route, server))
        val shouldRunTrace =
            traceClient != null &&
                route.points.size >= 2 &&
                (directions.tollsPending || (!directions.isSavedRoute && !hasCachedTunnels))
        val runningTrace =
            if (shouldRunTrace) {
                launchTollTrace(directions.request, directions.mode, route, server, activeVehicle, includeTolls = directions.tollsPending)
            } else {
                tollJob?.cancel()
                tollJob = null
                null
            }
        if (directions.mode != TravelMode.Car) {
            baselineJob?.cancel()
            baselineJob = null
            lezJob?.cancel()
            lezJob = null
            cameraJob?.cancel()
            cameraJob = null
            return
        }
        launchCameraCheck(route)
        if (!skipEmissionZoneLaunch) {
            launchEmissionZoneCheck(route, vehicle().sanitized())
        } else {
            lezJob?.cancel()
            lezJob = null
        }
        if (allowBaseline &&
            activeVehicle?.hasAvoids == true &&
            directions.avoidBaselineSeconds == null &&
            !routeKeepsAvoidedFeature(activeVehicle, route)
        ) {
            launchAvoidBaseline(route, server, waypoints, activeVehicle, runningTrace)
        } else {
            baselineJob?.cancel()
            baselineJob = null
        }
    }

    private fun launchEmissionZoneCheck(
        route: Route,
        fullVehicle: VehicleProfile,
    ) {
        lezJob?.cancel()
        lezJob =
            scope.launch {
                val warnings =
                    withContext(work) {
                        val zones = emissionZonesProvider()
                        evaluateRouteEmissionZones(route, fullVehicle, zones, nowAtPoint)
                    }
                state.update { current ->
                    if (current == null || current.mode != TravelMode.Car || (current.status as? RouteStatus.Found)?.route != route) {
                        current
                    } else {
                        current.copy(emissionZones = warnings)
                    }
                }
            }
    }

    private fun launchCameraCheck(
        route: Route,
        followCountryRules: Boolean = cameraRulesByCountry(),
    ) {
        if (state.value?.savedRoute?.lineOnly == true) return
        if (camerasFor == route && camerasForRule == followCountryRules && state.value?.cameras != null) return
        cameraJob?.cancel()
        cameraJob =
            scope.launch {
                val cameras = withContext(work) { camerasOnRoute(route, followCountryRules) } ?: return@launch
                val current = state.value ?: return@launch
                if (current.mode != TravelMode.Car || current.savedRoute?.lineOnly == true) return@launch
                if ((current.status as? RouteStatus.Found)?.route != route) return@launch
                camerasFor = route
                camerasForRule = followCountryRules
                state.value =
                    current.copy(
                        cameras = cameras,
                        cameraWarning = computeCameraWarning(current, route, current.progress, cameras = cameras),
                    )
            }
    }

    private fun computeCameraWarning(
        directions: Directions,
        route: Route,
        progress: RouteProgress?,
        cameras: RouteCameras? = directions.cameras,
        routeTunnels: RouteTunnels = directions.routeTunnels,
        enabled: Boolean = cameraWarnings(),
    ): CameraWarning? {
        if (!directions.guiding || directions.mode != TravelMode.Car || !enabled) return null
        val prog = progress ?: return null
        if (prog.offRoute || prog.arrived || cameras == null || cameras.isEmpty) return null
        if (directions.savedRoute != null && prog.offBy > OFF_ROUTE_METERS) return null
        val pointAlong =
            if (routePointAlongFor === route) {
                routePointAlong
            } else {
                cumulativeMeters(route.points).also {
                    routePointAlongFor = route
                    routePointAlong = it
                }
            }
        return activeCameraWarning(
            route = route,
            cameras = cameras,
            along = prog.along,
            cameraWarningsEnabled = true,
            routeTunnels = routeTunnels,
            pointAlong = pointAlong,
        )
    }

    private fun launchTollTrace(
        requestId: Int,
        mode: TravelMode,
        route: Route,
        server: String,
        activeVehicle: VehicleProfile?,
        includeTolls: Boolean,
    ): Job? {
        val traceClient = routing as? TollTraceRouting ?: return null
        tollJob?.cancel()
        tollJob =
            scope.launch {
                val traced = computeRouteTraceAttributes(route, mode, server, includeTolls, traceClient, work, activeVehicle)
                val tollGeo = traced?.tollGeo
                if (includeTolls && tollGeo != null) {
                    cacheTollGeo(tollGeoKeyFor(requestId, route, server, activeVehicle), tollGeo)
                }
                if (traced != null && traced.allSlicesSucceeded) {
                    cacheRouteTunnels(tunnelCacheKeyFor(mode, route, server), traced.tunnels)
                }
                state.update { current ->
                    if (current == null || current.mode != mode || (current.status as? RouteStatus.Found)?.route != route) {
                        current
                    } else {
                        val newTolledCountries = if (includeTolls) tollGeo?.tolledCountries ?: emptySet() else current.tolledCountries
                        val clearsAvoidBaseline =
                            includeTolls &&
                                current.vehicle?.let { routeKeepsAvoidedFeature(it, route, newTolledCountries) } == true
                        val nextTunnels = traced?.tunnels ?: current.routeTunnels
                        current.copy(
                            tollsPending = if (includeTolls) false else current.tollsPending,
                            routeCountries = if (includeTolls) tollGeo?.routeCountries ?: emptySet() else current.routeCountries,
                            tolledCountries = newTolledCountries,
                            nonVignetteTollSteps = if (includeTolls) tollGeo?.nonVignetteTollSteps else current.nonVignetteTollSteps,
                            avoidBaselineSeconds = if (clearsAvoidBaseline) null else current.avoidBaselineSeconds,
                            routeTunnels = nextTunnels,
                            cameraWarning = computeCameraWarning(current, route, current.progress, routeTunnels = nextTunnels),
                        )
                    }
                }
            }
        return tollJob
    }

    private data class RouteTunnelsKey(
        val mode: TravelMode,
        val points: List<GeoPoint>,
        val server: String,
    )

    private data class TollGeoKey(
        val request: Int,
        val points: List<GeoPoint>,
        val server: String,
        val heavy: Boolean,
    )

    private fun launchAvoidBaseline(
        route: Route,
        server: String,
        waypoints: List<RouteWaypoint>,
        activeVehicle: VehicleProfile,
        precedingTrace: Job?,
    ) {
        val baselineClient = routing as? AvoidBaselineRouting ?: return
        val baselineVehicle = activeVehicle.withoutAvoidsForRouting()
        baselineJob?.cancel()
        baselineJob =
            scope.launch {
                precedingTrace?.join()
                val before = state.value ?: return@launch
                if (before.guiding || before.mode != TravelMode.Car) return@launch
                if ((before.status as? RouteStatus.Found)?.route != route) return@launch
                val beforeVehicle = before.vehicle ?: return@launch
                if (!beforeVehicle.hasAvoids) return@launch
                if (routeKeepsAvoidedFeature(beforeVehicle, route, before.tolledCountries)) return@launch
                val answer = baselineClient.baselineRouteWaypoints(waypoints, baselineVehicle, server)
                val foundBase = answer as? RouteAnswer.Found ?: return@launch
                cacheAvoidBaseline(BaselineKey(waypoints, baselineVehicle, foundBase.server), foundBase.route.seconds)
                if (foundBase.server != server) return@launch
                state.update { current ->
                    if (current == null ||
                        current.guiding ||
                        current.mode != TravelMode.Car ||
                        (current.status as? RouteStatus.Found)?.route != route ||
                        current.vehicle?.hasAvoids != true
                    ) {
                        current
                    } else {
                        current.copy(avoidBaselineSeconds = foundBase.route.seconds)
                    }
                }
            }
    }

    private data class BaselineKey(
        val waypoints: List<RouteWaypoint>,
        val vehicle: VehicleProfile,
        val server: String,
    )

    private suspend fun routeWithAlternatives(
        waypoints: List<RouteWaypoint>,
        mode: TravelMode,
        activeVehicle: VehicleProfile?,
    ): RouteAnswer =
        if (waypoints.size == 2 && mode != TravelMode.Transit && routing is AlternativeRouting) {
            routing.routeWithAlternatives(waypoints.map { it.point }, mode, activeVehicle ?: VehicleProfile.Default)
        } else {
            routeWithVehicle(waypoints, mode, activeVehicle)
        }

    private suspend fun routeWithVehicle(
        waypoints: List<RouteWaypoint>,
        mode: TravelMode,
        activeVehicle: VehicleProfile?,
    ): RouteAnswer {
        if (waypoints.any { it.through } && routing is WaypointRouting) {
            return routing.routeWaypoints(waypoints, mode, activeVehicle ?: VehicleProfile.Default)
        }
        val points = waypoints.map { it.point }
        return (routing as? VehicleRouting)?.route(points, mode, activeVehicle ?: VehicleProfile.Default)
            ?: routing.route(points, mode)
    }

    /**
     * Starts guidance along the saved route in [base] from [position]: the line is matched to roads
     * ([TraceRouteRouting]; offline, unreachable or refused, it is followed as a line without turns).
     * Near the line ([NEAR_SAVED_LINE_METERS]) guidance starts at its nearest point, else at its start;
     * matched again once the line was reached, at the place Continue from here takes ([continuePlaceOnLine]).
     * A join point farther than [OFF_ROUTE_METERS] gets an approach leg first ([approachTo]).
     */
    private fun resolveSavedRoute(
        base: Directions,
        position: GeoPoint,
    ) {
        val saved = base.savedRoute ?: return
        val activeVehicle = activeVehicleFor(base.mode)
        cancelJobs()
        tollGeoCache.clear()
        val asked =
            base.copy(
                position = position,
                status = RouteStatus.Finding,
                routeFitted = true,
                fittedTransitId = null,
                shownStep = null,
                transitFocus = null,
                request = ++requests,
                vehicle = activeVehicle,
                tollsPending = false,
                routeCountries = emptySet(),
                tolledCountries = emptySet(),
                nonVignetteTollSteps = null,
                avoidBaselineSeconds = null,
                emissionZones = emptyList(),
                cameras = null,
                cameraWarning = null,
            )
        state.value = asked
        asking = asked
        val lastAlong = lastSavedAlong(saved)
        val previousTarget = saved.targetRoute
        request =
            scope.launch {
                val offline = OfflineMode.on
                val flattened = withContext(work) { flattenTrackLinesWithGaps(savedTrackLines.ifEmpty { listOf(saved.line) }) }
                val line = flattened.points
                if (line.size < 2) {
                    if (asking === asked) close()
                    return@launch
                }
                val proj = withContext(work) { projectOnLine(line, position) }
                val rawTraceAnswer =
                    if (!offline && routing is TraceRouteRouting) {
                        routing.traceRoute(line, asked.mode, activeVehicle ?: VehicleProfile.Default)
                    } else {
                        null
                    }
                if (asking !== asked || state.value?.guiding != true) return@launch
                reportRouting(rawTraceAnswer)
                val matched =
                    (rawTraceAnswer as? RouteAnswer.Found)?.takeIf { found ->
                        withContext(work) { matchedRouteCoversTrack(found.route, line, found.alternatives) }
                    }
                val traceAnswer =
                    if (rawTraceAnswer is RouteAnswer.Found && matched == null) {
                        RouteAnswer.NoRoute(NoRouteReason.NotConnected)
                    } else {
                        rawTraceAnswer
                    }
                val lineOnly = matched == null
                val fullRoute = matched?.route ?: withContext(work) { buildLineOnlyRoute(line, asked.mode) }
                val targetProj = withContext(work) { projectOnLine(fullRoute.points, position) }
                val startDist = metersBetween(position, fullRoute.points.first())
                val nearLine = targetProj.offMeters <= NEAR_SAVED_LINE_METERS || proj.offMeters <= NEAR_SAVED_LINE_METERS
                val nearClosingTail =
                    startDist <= NEAR_SAVED_LINE_METERS && targetProj.alongMeters >= targetProj.totalMeters - NEAR_SAVED_LINE_METERS
                val nearStart = startDist <= minOf(NEAR_SAVED_LINE_METERS, targetProj.offMeters + 25.0) || nearClosingTail
                // Matched again after the line was reached (Try again, Continue from here): as Continue from here.
                val continued =
                    if (saved.reachedLine) {
                        withContext(work) {
                            continuePlaceOnLine(
                                fullRoute,
                                position,
                                scaleSavedAlong(lastAlong, previousTarget, fullRoute),
                            )
                        }
                    } else {
                        null
                    }
                val joinAlong =
                    when {
                        continued != null -> continued.along
                        nearLine && !nearStart && targetProj.alongMeters > START_SNAP_METERS -> targetProj.alongMeters
                        else -> 0.0
                    }
                val joinPoint = continued?.point ?: if (joinAlong <= 0.0) fullRoute.points.first() else targetProj.closestPoint
                val approach =
                    approachTo(position, joinPoint, asked.mode, activeVehicle, mayAsk = !offline && traceAnswer != RouteAnswer.Unreachable)
                if (asking !== asked || state.value?.guiding != true) return@launch
                reportRouting(approach)
                val (route, approachMeters) = withContext(work) { joinedRoute(fullRoute, joinAlong, approach) }
                val updated =
                    saved.copy(
                        line = line,
                        targetRoute = fullRoute,
                        approachMeters = approachMeters,
                        joinedAlongMeters = joinAlong,
                        lineOnly = lineOnly,
                        lineOnlyNote = if (lineOnly) lineOnlyReasonText(traceAnswer, offline, flattened.hasLongPartGap) else null,
                        // Routing back or Try again in the same guidance keeps a line already reached.
                        reachedLine =
                            saved.reachedLine || (
                                approachMeters == 0.0 && metersBetween(
                                    position,
                                    joinPoint,
                                ) <= OFF_ROUTE_METERS
                            ),
                    )
                showSavedRoute(asked, updated, route, (traceAnswer as? RouteAnswer.Found)?.server ?: "line", position)
            }
    }

    /**
     * Takes the saved route in [directions] up again from [position]: at [joinAlong] metres along it
     * (leaving the first approach leg: its join point), or, when null (Continue from here), at the
     * place [continuePlaceOnLine] finds; after an approach leg when that is farther than
     * [OFF_ROUTE_METERS]. No approach found: the route stays and [Directions.noNewRoute] says why.
     */
    private fun joinSavedRoute(
        directions: Directions,
        position: GeoPoint,
        joinAlong: Double?,
    ) {
        val saved = directions.savedRoute ?: return
        val target = saved.targetRoute ?: return
        val server = (directions.status as? RouteStatus.Found)?.server ?: return
        request?.cancel()
        rerouted = position to timeSource.markNow()
        val activeVehicle = activeVehicleFor(directions.mode)
        val asked = directions.copy(rerouting = true, noNewRoute = null, stopNotice = null, vehicle = activeVehicle, cameraWarning = null)
        state.value = asked
        asking = asked
        val lastAlong = lastSavedAlong(saved)
        request =
            scope.launch {
                val (along, point) =
                    withContext(work) {
                        joinAlong?.let { it to pointAtAlong(target, it) }
                            ?: continuePlaceOnLine(target, position, lastAlong).let { it.along to it.point }
                    }
                val approach = approachTo(position, point, asked.mode, activeVehicle, mayAsk = !OfflineMode.on)
                val now = state.value
                if (asking !== asked || now == null || !now.guiding) return@launch
                reportRouting(approach)
                if (approach != null && approach !is RouteAnswer.Found) {
                    val failure = if (approach is RouteAnswer.NoRoute) RouteStatus.NoRoute(approach.reason) else RouteStatus.Unreachable
                    state.value = now.copy(rerouting = false, noNewRoute = failure, cameraWarning = null)
                    return@launch
                }
                val (route, approachMeters) = withContext(work) { joinedRoute(target, along, approach) }
                val updated = saved.copy(approachMeters = approachMeters, joinedAlongMeters = along)
                showSavedRoute(asked, updated, route, approach?.server ?: server, position)
            }
    }

    /** The last place on [saved]'s whole route, in metres along it (the active route may start with an approach leg). */
    private fun lastSavedAlong(saved: SavedRouteTarget): Double =
        saved.joinedAlongMeters + ((savedLocator?.place ?: 0.0) - saved.approachMeters).coerceAtLeast(0.0)

    /** A route from [position] to [point] on a saved line in [mode], when farther than [OFF_ROUTE_METERS] and a server [mayAsk]ed. */
    private suspend fun approachTo(
        position: GeoPoint,
        point: GeoPoint,
        mode: TravelMode,
        activeVehicle: VehicleProfile?,
        mayAsk: Boolean,
    ): RouteAnswer? =
        if (mayAsk && metersBetween(position, point) > OFF_ROUTE_METERS) {
            routeWithVehicle(listOf(RouteWaypoint(position), RouteWaypoint(point)), mode, activeVehicle)
        } else {
            null
        }

    /** The routing server's health after [answer] (null: none was asked). */
    private fun reportRouting(answer: RouteAnswer?) {
        when (answer) {
            is RouteAnswer.Found, is RouteAnswer.NoRoute -> health?.recovered(ServicePart.Routing)
            RouteAnswer.Unreachable -> health?.failed(ServicePart.Routing)
            null -> Unit
        }
    }

    /** [fullRoute] from [joinAlong] metres on, after the [approach] leg when one was found, and that leg's length. */
    private fun joinedRoute(
        fullRoute: Route,
        joinAlong: Double,
        approach: RouteAnswer?,
    ): Pair<Route, Double> {
        val remaining = sliceRouteFrom(fullRoute, joinAlong)
        if (approach !is RouteAnswer.Found) return remaining to 0.0
        val joined = combineApproachAndSavedRoute(approach.route, remaining)
        // Up to the saved line, with the straight step between the two when the approach ends beside it.
        return joined to cumulativeMeters(joined.points).last() - cumulativeMeters(remaining.points).last()
    }

    /** Guides along [route] for [saved] from [position], once [asked] is still the open request. */
    private suspend fun showSavedRoute(
        asked: Directions,
        saved: SavedRouteTarget,
        route: Route,
        server: String,
        position: GeoPoint,
    ) {
        val locator = withContext(work) { SavedLineLocator(route, startMark = bootTime.markNow()) }
        val now = state.value
        if (asking !== asked || now == null || !now.guiding) return
        savedLocator = locator
        offFixes = 0
        val initial =
            if (saved.approachMeters == 0.0) {
                locator.locate(position, accuracyMeters = null, fixMark = bootTime.markNow())?.takeIf { it.onLine }?.progress
            } else {
                null
            }
        val progress = initial ?: locator.held(metersBetween(position, route.points.first()))
        val waypoints = listOf(RouteWaypoint(position), RouteWaypoint(route.points.last()))
        val base =
            now.copy(
                status = RouteStatus.Found(route, server, waypoints.map { it.point }, askedWaypoints = waypoints),
                savedRoute = saved,
                position = position,
                realPosition = position,
                progress = progress,
                realProgress = progress,
                arrivedAt = now.arrivedAt(progress),
                rerouting = false,
                noNewRoute = null,
                positionEstimated = false,
                tunnelEstimated = false,
                waitingAtTunnelEnd = false,
                estimatingOutside = false,
                signalQuietFor = Duration.ZERO,
            )
        if (saved.lineOnly) {
            cameraJob?.cancel()
            cameraJob = null
            state.value = base.copy(cameras = null, cameraWarning = null)
            return
        }
        val updated = applyCarRouteExtras(base, route, server, waypoints, activeVehicleFor(now.mode), allowBaseline = false)
        if (asking !== asked || state.value?.guiding != true) return
        state.value = updated
        launchCarRouteExtras(route, server, waypoints, activeVehicleFor(now.mode), updated, allowBaseline = false)
    }

    /**
     * Asks for a new route from the guided user's position in [directions] to the place, the route
     * they are on kept on the map and guiding them meanwhile: once found it guides them from where
     * they are then (the map follows them, so it is not fitted); none found, the route they are on
     * stays and [Directions.noNewRoute] says why. Ended meanwhile, the answer is the card's route.
     */
    private fun reroute(
        directions: Directions,
        targetRemaining: List<RouteStop> = directions.stops.drop(directions.reachedStops),
        targetRemainingThrough: List<RouteThroughPoint> = remainingThroughPoints(directions, targetRemaining.size),
        targetRemainingBypass: List<RouteThroughPoint> = remainingBypassPoints(directions, targetRemaining.size),
        targetStopSources: List<Int> = emptyList(),
        preserveNewlyReached: Boolean = true,
        announcementText: String? = null,
        failureLabel: String? = null,
        bypassThrottle: Boolean = false,
        forStopChange: Boolean = false,
        switchingToDirect: Boolean = false,
    ) {
        val position = (if (directions.guiding) directions.realPositionAndProgress()?.first else directions.position) ?: return
        if (directions.savedRoute != null) {
            // Only a first approach leg is routed again; on the line, the user taps Continue from here.
            if (directions.savedRoute.leadsBackByItself) {
                joinSavedRoute(directions, position, directions.savedRoute.joinedAlongMeters)
            }
            return
        }
        request?.cancel()
        if (!directions.guiding) {
            tollJob?.cancel()
            tollJob = null
            baselineJob?.cancel()
            baselineJob = null
            cameraJob?.cancel()
            cameraJob = null
        }
        if (!bypassThrottle) rerouted = position to timeSource.markNow()
        if (!forStopChange) clearPendingStopChange()
        rebuildingForStopChange = forStopChange
        val activeVehicle = activeVehicleFor(directions.mode)
        val asked =
            directions.copy(
                rerouting = true,
                noNewRoute = null,
                stopNotice = null,
                vehicle = activeVehicle,
                avoidBaselineSeconds = if (directions.guiding) directions.avoidBaselineSeconds else null,
            )
        state.value = asked
        asking = asked
        request =
            scope.launch {
                val waypoints =
                    buildRouteWaypoints(position, targetRemaining, targetRemainingThrough, asked.place, targetRemainingBypass)
                val answer = routeWithVehicle(waypoints, asked.mode, activeVehicle)
                val now = state.value
                if (asking !== asked || now == null) return@launch
                val reportOutage = !(now.guiding && forStopChange)
                val status = statusOf(answer, reportFailure = reportOutage, waypoints = waypoints)
                val passedMeanwhile =
                    if (now.guiding && now.passedThrough > asked.passedThrough) {
                        now.throughPoints.subList(asked.passedThrough, now.passedThrough.coerceAtMost(now.throughPoints.size))
                    } else {
                        emptyList()
                    }
                val passedBypassMeanwhile =
                    if (now.guiding && now.passedBypass > asked.passedBypass) {
                        now.bypassPoints.subList(asked.passedBypass, now.passedBypass.coerceAtMost(now.bypassPoints.size))
                    } else {
                        emptyList()
                    }
                val newlyPassedThrough = passedMeanwhile.size.coerceAtMost(targetRemainingThrough.size)
                val newlyPassedBypass = passedBypassMeanwhile.size.coerceAtMost(targetRemainingBypass.size)
                // A stop change asked for stops and points of its own: a stop reached or a point passed
                // while it was out leaves them by its place in them, and they are asked for again.
                val adjusted =
                    if (forStopChange) {
                        stopsAndThroughAfterProgress(
                            stops = targetRemaining,
                            stopSources = targetStopSources,
                            points = targetRemainingThrough,
                            reachedBefore = if (now.guiding) now.reachedStops else 0,
                            passed = passedMeanwhile.map { it.point },
                        )
                    } else {
                        RemainingStopsAndThrough(targetRemaining, targetStopSources, targetRemainingThrough)
                    }
                val adjustedBypass =
                    if (forStopChange) {
                        stopsAndThroughAfterProgress(
                            stops = targetRemaining,
                            stopSources = targetStopSources,
                            points = targetRemainingBypass,
                            reachedBefore = if (now.guiding) now.reachedStops else 0,
                            passed = passedBypassMeanwhile.map { it.point },
                        ).throughPoints
                    } else {
                        targetRemainingBypass
                    }
                if (forStopChange &&
                    status is RouteStatus.Found &&
                    (
                        adjusted.stops != targetRemaining ||
                            adjusted.throughPoints != targetRemainingThrough ||
                            adjustedBypass != targetRemainingBypass
                    )
                ) {
                    pendingStops = adjusted.stops
                    pendingStopSources = adjusted.stopSources
                    pendingThrough = adjusted.throughPoints
                    pendingBypass = adjustedBypass
                    reroute(
                        directions = now,
                        targetRemaining = adjusted.stops,
                        targetRemainingThrough = adjusted.throughPoints,
                        targetRemainingBypass = adjustedBypass,
                        targetStopSources = adjusted.stopSources,
                        preserveNewlyReached = false,
                        announcementText = announcementText,
                        failureLabel = failureLabel,
                        bypassThrottle = true,
                        forStopChange = true,
                    )
                    return@launch
                }
                clearPendingStopChange()
                var foundStatus = status as? RouteStatus.Found
                var finalWaypoints = waypoints
                var finalBypassPoints =
                    if (foundStatus != null) {
                        snapThroughPointsToRoute(foundStatus.route, targetRemainingBypass, targetRemaining.size)
                    } else {
                        targetRemainingBypass
                    }
                var finalPassedBypass = if (preserveNewlyReached) newlyPassedBypass else 0
                var finalEmissionBypass: RouteEmissionBypass? =
                    preservedEmissionBypass(
                        previousBypass = now.emissionBypass,
                        bypassPoints = finalBypassPoints,
                        passedBypass = finalPassedBypass,
                        routesCount = foundStatus?.routes?.size ?: 0,
                        selectedIndex = foundStatus?.selectedIndex ?: 0,
                    )
                var precomputedZones: List<RouteEmissionZoneWarning>? = null
                if (foundStatus != null && now.guiding && now.mode == TravelMode.Car && !now.userChoseDirect &&
                    !switchingToDirect && targetRemainingThrough.isEmpty()
                ) {
                    val fullVehicle = vehicle().sanitized()
                    val zones =
                        if (fullVehicle.canBeBlockedByEmissionZone()) {
                            withContext(work) { emissionZonesProvider() }
                        } else {
                            emptyList()
                        }
                    if (zones.isNotEmpty()) {
                        val cleanWaypoints = buildRouteWaypoints(position, targetRemaining, targetRemainingThrough, asked.place)
                        val bypassOutcome =
                            resolveCarEmissionBypass(
                                directRoute = foundStatus.route,
                                returnedAlternatives = emptyList(),
                                waypoints = cleanWaypoints,
                                stopsCount = targetRemaining.size,
                                vehicle = fullVehicle,
                                zones = zones,
                                nowAtPoint = nowAtPoint,
                                allowAutoTake = true,
                                allowThroughSearch = true,
                                queryBypassRoute = { candWaypoints ->
                                    val candAnswer = routeWithVehicle(candWaypoints, TravelMode.Car, activeVehicle)
                                    (candAnswer as? RouteAnswer.Found)?.route
                                },
                            )
                        if (asking !== asked || state.value == null) return@launch
                        val hasActiveBypassPoints = finalBypassPoints.drop(finalPassedBypass).isNotEmpty()
                        if (bypassOutcome.bypass?.taken == true) {
                            val chosenRoute = bypassOutcome.routes[bypassOutcome.selectedIndex]
                            finalBypassPoints = bypassOutcome.bypassPoints
                            finalPassedBypass = 0
                            finalEmissionBypass = bypassOutcome.bypass
                            finalWaypoints =
                                buildRouteWaypoints(position, targetRemaining, targetRemainingThrough, asked.place, finalBypassPoints)
                            foundStatus =
                                foundStatus.copy(
                                    route = chosenRoute,
                                    routes = bypassOutcome.routes,
                                    selectedIndex = bypassOutcome.selectedIndex,
                                    alternativeOptions = bypassOutcome.alternativeOptions,
                                    askedWaypoints = finalWaypoints,
                                )
                            precomputedZones = bypassOutcome.selectedWarnings
                        } else if (!hasActiveBypassPoints && bypassOutcome.bypass != null && bypassOutcome.routes.size > 1) {
                            finalEmissionBypass = bypassOutcome.bypass
                            foundStatus =
                                foundStatus.copy(
                                    route = bypassOutcome.routes[bypassOutcome.selectedIndex],
                                    routes = bypassOutcome.routes,
                                    selectedIndex = bypassOutcome.selectedIndex,
                                    alternativeOptions = bypassOutcome.alternativeOptions,
                                )
                            precomputedZones = bypassOutcome.selectedWarnings
                        } else {
                            finalEmissionBypass =
                                preservedEmissionBypass(
                                    previousBypass = now.emissionBypass,
                                    bypassPoints = finalBypassPoints,
                                    passedBypass = finalPassedBypass,
                                    routesCount = foundStatus.routes.size,
                                    selectedIndex = foundStatus.selectedIndex,
                                )
                            precomputedZones = bypassOutcome.selectedWarnings
                        }
                    }
                }
                val latestNow = state.value
                if (asking !== asked || latestNow == null) return@launch
                var updatedWaypoints: List<RouteWaypoint>? = null
                val updatedState =
                    when {
                        !latestNow.guiding -> {
                            if (foundStatus != null) {
                                updatedWaypoints = finalWaypoints
                                val snapped = snapThroughPointsToRoute(foundStatus.route, targetRemainingThrough, targetRemaining.size)
                                applyCarRouteExtras(
                                    base =
                                        latestNow.copy(
                                            status = foundStatus,
                                            stops = targetRemaining,
                                            reachedStops = 0,
                                            throughPoints = snapped,
                                            passedThrough = 0,
                                            bypassPoints = finalBypassPoints,
                                            passedBypass = 0,
                                            emissionBypass = finalEmissionBypass,
                                            userChoseDirect = latestNow.userChoseDirect || switchingToDirect,
                                        ),
                                    route = foundStatus.route,
                                    server = foundStatus.server,
                                    waypoints = finalWaypoints,
                                    activeVehicle = activeVehicle,
                                    allowBaseline = true,
                                    precomputedEmissionZones = precomputedZones,
                                )
                            } else {
                                latestNow.copy(
                                    status = status,
                                    tollsPending = false,
                                    routeCountries = emptySet(),
                                    tolledCountries = emptySet(),
                                    nonVignetteTollSteps = null,
                                    avoidBaselineSeconds = null,
                                    cameras = null,
                                )
                            }
                        }

                        foundStatus != null -> {
                            updatedWaypoints = finalWaypoints
                            offFixes = 0
                            val newlyReached =
                                if (preserveNewlyReached) {
                                    (latestNow.reachedStops - asked.reachedStops).coerceIn(0, targetRemaining.size)
                                } else {
                                    0
                                }
                            val snapped = snapThroughPointsToRoute(foundStatus.route, targetRemainingThrough, targetRemaining.size)
                            val keptPassed = if (preserveNewlyReached) newlyPassedThrough else 0
                            tunnelEstimator.reset(keepCarriedSpeed = true)
                            val realPos = latestNow.realPosition ?: latestNow.position
                            val progress = realPos?.let { routeProgress(foundStatus.route, it, accuracyMeters = accuracy) }
                            tunnelEstimator.reanchorOnRoute(foundStatus.route, progress)
                            applyCarRouteExtras(
                                base =
                                    latestNow.copy(
                                        status = foundStatus,
                                        stops = targetRemaining,
                                        reachedStops = newlyReached,
                                        throughPoints = snapped,
                                        passedThrough = keptPassed,
                                        bypassPoints = finalBypassPoints,
                                        passedBypass = finalPassedBypass,
                                        emissionBypass = finalEmissionBypass,
                                        userChoseDirect = latestNow.userChoseDirect || switchingToDirect,
                                        position = if (latestNow.guiding) realPos else latestNow.position,
                                        realPosition = if (latestNow.guiding) realPos else latestNow.realPosition,
                                        progress = progress,
                                        realProgress = progress,
                                        arrivedAt = latestNow.arrivedAt(progress),
                                        rerouting = false,
                                        positionEstimated = false,
                                        tunnelEstimated = false,
                                        waitingAtTunnelEnd = false,
                                        estimatingOutside = false,
                                        signalQuietFor = Duration.ZERO,
                                        announcement =
                                            announcementText?.let { GuidanceAnnouncement(++announcements, it) }
                                                ?: latestNow.announcement,
                                        stopNotice = null,
                                    ),
                                route = foundStatus.route,
                                server = foundStatus.server,
                                waypoints = finalWaypoints,
                                activeVehicle = activeVehicle,
                                allowBaseline = false,
                                precomputedEmissionZones = precomputedZones,
                            )
                        }

                        forStopChange -> {
                            val prefix = failureLabel ?: "Couldn't update stops"
                            val reason = routeNotice(latestNow.copy(status = status))?.text
                            val message = if (reason != null) "$prefix: $reason" else prefix
                            latestNow.copy(rerouting = false, stopNotice = GuidanceAnnouncement(++stopNotices, message))
                        }

                        else -> {
                            latestNow.copy(rerouting = false, noNewRoute = status)
                        }
                    }
                state.value = updatedState
                if (foundStatus != null && updatedWaypoints != null) {
                    launchCarRouteExtras(
                        route = foundStatus.route,
                        server = foundStatus.server,
                        waypoints = updatedWaypoints,
                        activeVehicle = activeVehicle,
                        directions = updatedState,
                        allowBaseline = !latestNow.guiding,
                        skipEmissionZoneLaunch = precomputedZones != null,
                    )
                } else if (!latestNow.guiding) {
                    tollJob?.cancel()
                    tollJob = null
                    baselineJob?.cancel()
                    baselineJob = null
                    cameraJob?.cancel()
                    cameraJob = null
                }
            }
    }

    /** The status of [answer]; every server failing names routing in [health] until one answers. */
    private fun statusOf(
        answer: RouteAnswer,
        reportFailure: Boolean = true,
        waypoints: List<RouteWaypoint> = emptyList(),
    ): RouteStatus {
        val points = waypoints.map { it.point }
        val status =
            when (answer) {
                is RouteAnswer.Found -> {
                    val allRoutes =
                        if (waypoints.size == 2 && answer.alternatives.isNotEmpty()) {
                            listOf(answer.route) + answer.alternatives
                        } else {
                            listOf(answer.route)
                        }
                    RouteStatus.Found(
                        answer.route,
                        answer.server,
                        points,
                        routes = allRoutes,
                        selectedIndex = 0,
                        askedWaypoints = waypoints,
                    )
                }

                is RouteAnswer.NoRoute -> {
                    RouteStatus.NoRoute(answer.reason)
                }

                RouteAnswer.Unreachable -> {
                    RouteStatus.Unreachable
                }
            }
        if (status == RouteStatus.Unreachable) {
            if (reportFailure) health?.failed(ServicePart.Routing)
        } else {
            health?.recovered(ServicePart.Routing)
        }
        return status
    }

    private fun remainingThroughPoints(
        directions: Directions,
        remainingStopsCount: Int,
    ): List<RouteThroughPoint> =
        directions.throughPoints
            .drop(directions.passedThrough)
            .filter { it.legIndex >= directions.reachedStops }
            .map { tp -> tp.copy(legIndex = (tp.legIndex - directions.reachedStops).coerceIn(0, remainingStopsCount)) }

    private fun preservedEmissionBypass(
        previousBypass: RouteEmissionBypass?,
        bypassPoints: List<RouteThroughPoint>,
        passedBypass: Int,
        routesCount: Int,
        selectedIndex: Int,
    ): RouteEmissionBypass? {
        val activePoints = bypassPoints.drop(passedBypass)
        if (activePoints.isEmpty()) return null
        val hasDirectInRoutes =
            previousBypass != null &&
                previousBypass.directRouteIndex in 0 until routesCount &&
                previousBypass.directRouteIndex != selectedIndex &&
                routesCount > 1
        return if (hasDirectInRoutes) {
            previousBypass.copy(
                taken = true,
                bypassRouteIndex = selectedIndex,
                bypassThroughPoints = activePoints,
            )
        } else {
            RouteEmissionBypass(
                avoidedZoneNames = previousBypass?.avoidedZoneNames.orEmpty(),
                extraSeconds = Double.NaN,
                taken = true,
                directRouteIndex = -1,
                bypassRouteIndex = selectedIndex,
                bypassThroughPoints = activePoints,
            )
        }
    }

    private fun remainingBypassPoints(
        directions: Directions,
        remainingStopsCount: Int,
    ): List<RouteThroughPoint> =
        directions.bypassPoints
            .drop(directions.passedBypass)
            .filter { it.legIndex >= directions.reachedStops }
            .map { tp -> tp.copy(legIndex = (tp.legIndex - directions.reachedStops).coerceIn(0, remainingStopsCount)) }

    private fun buildRouteWaypoints(
        start: GeoPoint,
        stops: List<RouteStop>,
        throughPoints: List<RouteThroughPoint>,
        end: GeoPoint,
        bypassPoints: List<RouteThroughPoint> = emptyList(),
    ): List<RouteWaypoint> =
        buildList {
            add(RouteWaypoint(start))
            for (leg in 0..stops.size) {
                for (tp in throughPoints) {
                    if (tp.legIndex == leg) add(RouteWaypoint(tp.point, through = true))
                }
                for (bp in bypassPoints) {
                    if (bp.legIndex == leg) add(RouteWaypoint(bp.point, through = true))
                }
                if (leg < stops.size) {
                    add(RouteWaypoint(stops[leg].point))
                }
            }
            add(RouteWaypoint(end))
        }

    private fun routeDragFailureMessage(status: RouteStatus): String =
        when (status) {
            is RouteStatus.NoRoute -> {
                when (status.reason) {
                    NoRouteReason.NoRoadNear -> "No road near that point"
                    NoRouteReason.TooFar -> "Route is too far"
                    NoRouteReason.NotConnected -> "Can't route through that point"
                    NoRouteReason.NoTransitTrips -> "Can't route through that point"
                }
            }

            RouteStatus.Unreachable -> {
                if (to.pubky.maps.net.OfflineMode.on) "Routes need a connection" else "Can't reach routing"
            }

            else -> {
                "Couldn't update route"
            }
        }

    private fun transitStatusOf(answer: TransitPlanAnswer): RouteStatus {
        val status =
            when (answer) {
                is TransitPlanAnswer.Found -> {
                    lastTransitAnswerMark = timeSource.markNow()
                    RouteStatus.TransitFound(answer.plan)
                }

                TransitPlanAnswer.NoTrips -> {
                    RouteStatus.NoRoute(NoRouteReason.NoTransitTrips)
                }

                TransitPlanAnswer.Unreachable -> {
                    RouteStatus.Unreachable
                }
            }
        if (status == RouteStatus.Unreachable) health?.failed(ServicePart.Routing) else health?.recovered(ServicePart.Routing)
        return status
    }
}
