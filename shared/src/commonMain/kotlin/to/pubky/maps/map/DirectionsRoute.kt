package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import org.maplibre.compose.location.LocationAccuracyAuthorization
import org.maplibre.compose.location.LocationPermission
import org.maplibre.compose.location.LocationState
import org.maplibre.compose.location.LocationTrackingStatus
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.extensions.inMeters
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerLists
import to.pubky.maps.config.Service
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkStop
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.links.LinkedPlaces
import to.pubky.maps.links.OsmId
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.RouteStartChoice
import to.pubky.maps.place.geoUri
import to.pubky.maps.place.placeActionPoint
import to.pubky.maps.place.title
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceBackground
import to.pubky.maps.routing.MAX_ROUTE_STOPS
import to.pubky.maps.routing.NoLocationReason
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.RouteThroughPoint
import to.pubky.maps.routing.TransitRunState
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.ui.Space
import kotlin.time.Duration

/** Converts a MapLibre [Position] to a [GeoPoint], or null if non-finite or outside WGS84 bounds. */
internal fun Position.toGeoPointOrNull(): GeoPoint? = geoPointOrNull(latitude, longitude)

private data class FixSample(
    val point: GeoPoint,
    val accuracyMeters: Double?,
    val age: Duration,
)

private fun LocationState.currentFixSample(): FixSample? {
    val loc = lastLocation ?: return null
    val pt = loc.position.toGeoPointOrNull() ?: return null
    val acc = guidanceAccuracyMeters(loc.horizontalAccuracy?.inMeters)
    val age = lastLocationMeasurementMark?.elapsedNow()?.coerceAtLeast(Duration.ZERO) ?: Duration.ZERO
    return FixSample(pt, acc, age)
}

/**
 * What Directions on a place page does: directions to the place from the user's position (from the
 * place back to it when reversed), which it asks for as the my-location button does (the permission
 * only now, location turned back on), and hands to [directions] once it is known. Without one the directions say why.
 * Directions from a chosen start ([DirectionsController.startFor]) need no position: nothing is asked.
 */
@Composable
fun rememberStartDirections(
    directions: DirectionsController,
    locationState: LocationState,
): StartDirections {
    val scope = rememberCoroutineScope()

    fun waiting() = directions.directions.value?.status == RouteStatus.Locating
    LaunchedEffect(directions, locationState) {
        snapshotFlow { locationState.currentFixSample() }
            .mapNotNull { it }
            .collect { (pt, acc, age) -> directions.located(pt, acc, age) }
    }
    // Only changes count: the permission is not granted yet while its dialog shows (also when the
    // activity is recreated under the dialog). A dialog dismissed without an answer changes nothing:
    // the controller's timeout ends the wait then, saying access was not allowed ([missingPositionReason]).
    LaunchedEffect(directions, locationState) {
        val savedWhyMissing = {
            missingPositionReason(
                locationState.permission,
                locationState.status is LocationTrackingStatus.Unavailable,
                requirePrecise = true,
            )
        }
        snapshotFlow { locationState.permission }
            .drop(1)
            .collect { permission ->
                val current = directions.directions.value ?: return@collect
                if (current.status == RouteStatus.Locating) {
                    when {
                        permission is LocationPermission.NotGranted -> {
                            directions.locationMissing(missingPositionReason(permission, trackingUnavailable = false))
                        }

                        current.isSavedRoute && isApproximateLocation(permission) -> {
                            directions.locationMissing(savedWhyMissing())
                        }
                    }
                } else if (current.isSavedRoute && current.status is RouteStatus.NoLocation) {
                    directions.restartSavedRouteLocation(savedWhyMissing)
                    when {
                        // Any permission short of Granted, as in missingPositionReason: no dialog is up for a route
                        // showing a notice, so waiting would only end in the same notice after the timeout.
                        // (Android's provider reports NotDetermined as NotGranted today.)
                        permission !is LocationPermission.Granted || isApproximateLocation(permission) -> {
                            directions.locationMissing(savedWhyMissing())
                        }

                        locationState.status is LocationTrackingStatus.Unavailable -> {
                            directions.locationMissing(NoLocationReason.LocationOff)
                        }

                        else -> {
                            val sample = locationState.currentFixSample()
                            if (sample != null) directions.located(sample.point, sample.accuracyMeters, sample.age)
                        }
                    }
                }
            }
    }
    LaunchedEffect(directions, locationState) {
        snapshotFlow { locationState.status is LocationTrackingStatus.Unavailable }
            .drop(1)
            .collect { unavailable ->
                if (!waiting()) return@collect
                if (unavailable) {
                    directions.locationMissing(NoLocationReason.LocationOff)
                } else if (directions.directions.value?.isSavedRoute == true && isApproximateLocation(locationState.permission)) {
                    directions.locationMissing(NoLocationReason.Approximate)
                }
            }
    }
    // Read when the controller's wait for a position ends, not now: the dialog's answer comes meanwhile.
    val whyMissing = {
        missingPositionReason(locationState.permission, locationState.status is LocationTrackingStatus.Unavailable)
    }
    return remember(directions, locationState) {
        StartDirections { uri, to, osm, reversed, stops, mode, mayAsk, throughPoints ->
            val chosenMode = mode ?: directions.directions.value?.mode
            val fix = locationState.lastLocation?.position?.toGeoPointOrNull()
            val step =
                directionsLocationStep(
                    fromChosenStart = directions.startFor(uri, to, osm) != null,
                    permission = locationState.permission,
                    trackingUnavailable = locationState.status is LocationTrackingStatus.Unavailable,
                    hasFix = fix != null,
                    mayAsk = mayAsk,
                )
            val startAt = { pos: GeoPoint? ->
                if (chosenMode != null) {
                    directions.start(uri, to, pos, reversed, whyMissing, osm, stops, mode = chosenMode, throughPoints = throughPoints)
                } else {
                    directions.start(uri, to, pos, reversed, whyMissing, osm, stops, throughPoints = throughPoints)
                }
            }
            if (step == null) {
                startAt(fix)
                return@StartDirections
            }
            when (step) {
                MyLocationStep.MoveToLastFix -> {
                    startAt(fix)
                }

                MyLocationStep.CenterOnNextFix -> {
                    startAt(null)
                }

                MyLocationStep.RetryThenCenter -> {
                    startAt(null)
                    scope.retryLocationFor(
                        directions = directions,
                        retry = locationState::retry,
                        unavailable = snapshotFlow { locationState.status is LocationTrackingStatus.Unavailable },
                    )
                }

                MyLocationStep.ExplainPermissionOff -> {
                    startAt(null)
                    directions.locationMissing(missingPositionReason(locationState.permission, trackingUnavailable = false))
                }

                MyLocationStep.RequestPermission -> {
                    startAt(null)
                    locationState.requestPermission()
                }
            }
        }
    }
}

/** Handles starting saved-route guidance and resuming its location wait on return from Settings. */
class TrackGuidanceStarter(
    val start: (OpenTrack, TravelMode) -> Unit,
    val retryLocation: () -> Unit,
)

/**
 * Starts turn-by-turn (or line-only fallback) guidance along an opened [OpenTrack] in the chosen
 * [TravelMode], reusing the location permission/retry flow and foreground guidance service hook.
 */
@Composable
fun rememberStartTrackGuidance(
    directions: DirectionsController,
    locationState: LocationState,
    guidanceBackground: GuidanceBackground? = null,
): TrackGuidanceStarter {
    val scope = rememberCoroutineScope()
    val currentBackground by rememberUpdatedState(guidanceBackground)
    val whyMissing = {
        missingPositionReason(
            locationState.permission,
            locationState.status is LocationTrackingStatus.Unavailable,
            requirePrecise = true,
        )
    }
    return remember(directions, locationState) {
        TrackGuidanceStarter(
            start = { track, mode ->
                val begin = {
                    val sample = locationState.currentFixSample()
                    val step =
                        directionsLocationStep(
                            fromChosenStart = false,
                            permission = locationState.permission,
                            trackingUnavailable = locationState.status is LocationTrackingStatus.Unavailable,
                            hasFix = sample != null,
                            mayAsk = true,
                        )
                    when (step) {
                        null, MyLocationStep.MoveToLastFix -> {
                            directions.startSavedRoute(
                                track,
                                mode,
                                sample?.point,
                                sample?.accuracyMeters,
                                sample?.age ?: Duration.ZERO,
                                whyMissing,
                            )
                        }

                        MyLocationStep.CenterOnNextFix -> {
                            directions.startSavedRoute(track, mode, null, whyMissing = whyMissing)
                        }

                        MyLocationStep.RetryThenCenter -> {
                            directions.startSavedRoute(track, mode, null, whyMissing = whyMissing)
                            scope.retryLocationFor(
                                directions = directions,
                                retry = locationState::retry,
                                unavailable = snapshotFlow { locationState.status is LocationTrackingStatus.Unavailable },
                            )
                        }

                        MyLocationStep.ExplainPermissionOff -> {
                            directions.startSavedRoute(track, mode, null, whyMissing = whyMissing)
                            directions.locationMissing(missingPositionReason(locationState.permission, trackingUnavailable = false))
                        }

                        MyLocationStep.RequestPermission -> {
                            directions.startSavedRoute(track, mode, null, whyMissing = whyMissing)
                            locationState.requestPermission()
                        }
                    }
                }
                val bg = currentBackground
                if (bg != null) bg.prepareStart(begin) else begin()
            },
            retryLocation = {
                val waiting = directions.directions.value
                if (waiting != null && waiting.isSavedRoute && waiting.status is RouteStatus.NoLocation) {
                    val sample = locationState.currentFixSample()
                    val step =
                        directionsLocationStep(
                            fromChosenStart = false,
                            permission = locationState.permission,
                            trackingUnavailable = locationState.status is LocationTrackingStatus.Unavailable,
                            hasFix = sample != null,
                            mayAsk = true,
                        )
                    when (step) {
                        null, MyLocationStep.MoveToLastFix -> {
                            directions.restartSavedRouteLocation(whyMissing)
                            if (sample != null) directions.located(sample.point, sample.accuracyMeters, sample.age)
                        }

                        MyLocationStep.CenterOnNextFix -> {
                            directions.restartSavedRouteLocation(whyMissing)
                        }

                        MyLocationStep.RetryThenCenter -> {
                            directions.restartSavedRouteLocation(whyMissing)
                            scope.retryLocationFor(
                                directions = directions,
                                retry = locationState::retry,
                                unavailable = snapshotFlow { locationState.status is LocationTrackingStatus.Unavailable },
                            )
                        }

                        MyLocationStep.ExplainPermissionOff -> {
                            directions.locationMissing(missingPositionReason(locationState.permission, trackingUnavailable = false))
                        }

                        MyLocationStep.RequestPermission -> {
                            directions.restartSavedRouteLocation(whyMissing)
                            locationState.requestPermission()
                        }
                    }
                }
            },
        )
    }
}

/**
 * Whether directions with [status] ask for the user's position again when the app comes back to the
 * foreground: only while they say the phone's location is off ([NoLocationReason.LocationOff]),
 * which the user may just have turned on in its setting. Directions waiting for the permission dialog,
 * or told the permission is off, are left as they are.
 */
internal fun asksAgainOnReturn(status: RouteStatus): Boolean =
    status is RouteStatus.NoLocation && status.reason == NoLocationReason.LocationOff

internal fun isApproximateLocation(permission: LocationPermission): Boolean =
    (permission as? LocationPermission.Granted)?.accuracy == LocationAccuracyAuthorization.Approximate

/**
 * Why the user's position is missing with [permission] and the phone's location [trackingUnavailable]
 * as they are now: also asked when no position came in time, as a refused or dismissed permission
 * dialog need not change the permission the app sees. Saved routes set [requirePrecise] to reject
 * approximate-only permission instead of waiting forever.
 */
internal fun missingPositionReason(
    permission: LocationPermission,
    trackingUnavailable: Boolean,
    requirePrecise: Boolean = false,
): NoLocationReason =
    when {
        permission is LocationPermission.NotGranted && permission.canRequest == false -> NoLocationReason.AccessOff

        // Refused, dismissed or not answered yet (NotDetermined): a tap asks with the dialog again.
        permission !is LocationPermission.Granted -> NoLocationReason.AccessNotAllowed

        trackingUnavailable -> NoLocationReason.LocationOff

        requirePrecise && isApproximateLocation(permission) -> NoLocationReason.Approximate

        else -> NoLocationReason.NoFix
    }

/**
 * What Directions do about the user's position: nothing from a chosen start (null: no permission
 * asked, no position awaited), else what the my-location button does ([myLocationStep]). Without
 * [mayAsk] (a route restored at start, which nobody tapped) the permission's dialog stays away: the
 * directions say that location access is needed, with a button that asks.
 */
internal fun directionsLocationStep(
    fromChosenStart: Boolean,
    permission: LocationPermission,
    trackingUnavailable: Boolean,
    hasFix: Boolean,
    mayAsk: Boolean = true,
): MyLocationStep? {
    if (fromChosenStart) return null
    val step = myLocationStep(permission, trackingUnavailable, hasFix)
    return if (step == MyLocationStep.RequestPermission && !mayAsk) MyLocationStep.ExplainPermissionOff else step
}

/**
 * How a place page opens directions ([rememberStartDirections]): to the place's link at a point, with
 * its OpenStreetMap element, which tells it from a chosen start beside it ([RouteStart.isPlace]).
 * `mayAsk` is false for a route nobody tapped (restored at start): no permission dialog then.
 */
fun interface StartDirections {
    operator fun invoke(
        uri: String,
        to: GeoPoint,
        osm: OsmId?,
        reversed: Boolean,
        stops: List<RouteStop>,
        mode: TravelMode?,
        mayAsk: Boolean,
        throughPoints: List<RouteThroughPoint>,
    )
}

internal operator fun StartDirections.invoke(
    uri: String,
    to: GeoPoint,
    osm: OsmId?,
    reversed: Boolean,
    stops: List<RouteStop>,
    mode: TravelMode?,
    mayAsk: Boolean,
) = invoke(uri, to, osm, reversed, stops, mode, mayAsk, emptyList())

internal operator fun StartDirections.invoke(
    uri: String,
    to: GeoPoint,
    osm: OsmId?,
    reversed: Boolean,
    stops: List<RouteStop>,
    throughPoints: List<RouteThroughPoint> = emptyList(),
) = invoke(uri, to, osm, reversed, stops, null, true, throughPoints)

/** Directions on the page of [place] at [to], from [start]: to the place, none without a point. */
internal fun directionsAction(
    start: StartDirections,
    place: PlaceRef,
    to: GeoPoint?,
): (() -> Unit)? = to?.let { point -> { start(place.uri, point, place.osm, false, emptyList()) } }

/**
 * [directions] asked again (Try again, back from Settings): the same place, the same way round, the
 * same stops and `through` points.
 */
internal fun StartDirections.again(directions: Directions) =
    this(directions.placeUri, directions.place, directions.placeOsm, directions.reversed, directions.stops, directions.throughPoints)

/**
 * "Start here" on the page of [page]'s place, for [directions]: chosen while [chosen] is the place,
 * choosing it under the page's title. None without routing or a point to start from, as Directions.
 */
internal fun routeStartChoice(
    directions: DirectionsController?,
    chosen: RouteStart?,
    page: PlacePageState,
): RouteStartChoice? {
    if (directions == null) return null
    val point = placeActionPoint(page.place, page.card) ?: return null
    val isStart = chosen?.isPlace(page.place.uri, point, page.place.osm) == true
    return RouteStartChoice(
        chosen = isStart,
        onToggle = {
            if (isStart) directions.clearStart() else directions.chooseStart(RouteStart(page.place.uri, point, page.title, page.place.osm))
        },
    )
}

/**
 * The credits under a route: those of the server in the list that found it (the first one's while
 * none has), and the link to report a wrong road in OpenStreetMap that FOSSGIS' terms ask for.
 */
fun routeCredits(
    servers: ServerLists,
    server: String?,
): List<AttributionLink> {
    val list = servers[Service.Valhalla]
    val entry = list.firstOrNull { it.url == server } ?: list.first()
    val credits = entry.attribution.ifEmpty { listOf(ServerDefaults.openStreetMap) }
    return credits + ServerDefaults.fixTheMap
}

/**
 * The credits under a public transport trip: those of the server in [Service.PublicTransport] that
 * answered (defaulting to the first configured entry), Opendata.ch when Swiss occupancy/platforms
 * enriched the trips, and the OSM error-report link.
 */
fun transitCredits(
    servers: ServerLists,
    server: String?,
    enrichedBySwiss: Boolean = false,
): List<AttributionLink> {
    val list = servers[Service.PublicTransport]
    val entry = list.firstOrNull { it.url == server } ?: list.first()
    val base = entry.attribution.ifEmpty { listOf(ServerDefaults.transitous, ServerDefaults.openStreetMap) }
    val swiss = listOfNotNull(ServerDefaults.opendataChTimetable.takeIf { enrichedBySwiss })
    return (base + swiss + ServerDefaults.fixTheMap).distinctBy { it.url }
}

/** Room around a fitted route, past the map's edges of [room]; less in a room under 4 x as tall or wide. */
private val ROUTE_MARGIN = Space.xxl

/** The least map, across and down, that a route is fitted into: less is no map in view. */
private val ROUTE_MIN_ROOM = 24.dp

/** The least map, across and down, a phone sheet at its top stop leaves for a route; less is the page covering the map. */
private val ROUTE_ROOM_AT_TOP = ROUTE_MARGIN * 2 + 96.dp

/** The map a place page leaves in view ([room]), and whether the phone sheet is at its top stop ([sheetAtTop]). */
data class PageRoom(
    val room: DpRect,
    val sheetAtTop: Boolean,
) {
    /**
     * Whether a found route is fitted into [room] now. Not while the page covers the map: the sheet at
     * its top leaves no map, with the route's steps open, or a strip ([ROUTE_ROOM_AT_TOP]) when the page
     * is short; nor while there is about no map in view ([ROUTE_MIN_ROOM]), as while the sheet is
     * dragged up to its top. A lower stop's room is taken however small: at the largest font, or on a
     * short phone, the lowest stop leaves about 120 dp of map or less, and the route is fitted there
     * between smaller margins ([routeFitPadding]).
     */
    val holdsRoute: Boolean
        get() {
            val least = if (sheetAtTop) ROUTE_ROOM_AT_TOP else ROUTE_MIN_ROOM
            return room.right - room.left >= least && room.bottom - room.top >= least
        }
}

/**
 * The room a found route is fitted into, from [rooms] (the map its place page leaves in view): the
 * first room that holds the route ([PageRoom.holdsRoute]) and stays the same for [settleMs]. The room
 * is reported on every frame of the sheet's move, so a route found while the page covers the map
 * waits for where the sheet rests with the map in view. Null when the page reports no room within
 * [OPEN_ROOM_WAIT_MS]: a page laid out anew (a rotation, a return from Settings) reports its room in
 * its first frames, and the route is not fitted behind it meanwhile.
 */
internal suspend fun routeRoom(
    rooms: Flow<PageRoom?>,
    settleMs: Long = ROOM_SETTLE_MS,
): DpRect? {
    withTimeoutOrNull(OPEN_ROOM_WAIT_MS) { rooms.filterNotNull().first() } ?: return null
    return settled(rooms, settleMs).first { it.holdsRoute }.room
}

/**
 * The box that brings [ends] (a route's start and place, when no route came between them) into view:
 * the two points with at least [ENDS_MARGIN_DEGREES] around each, so a start a few metres from the
 * place (no road near it) is shown in its street, not at the map's closest zoom.
 */
internal fun endsBounds(ends: Pair<GeoPoint, GeoPoint>): BoundingBox = endsBounds(listOf(ends.first, ends.second))

/**
 * The box that brings all [points] (a route's start, any intermediate stops, and destination) into view
 * with at least [ENDS_MARGIN_DEGREES] around them, taking the shorter arc across the antimeridian.
 */
internal fun endsBounds(points: List<GeoPoint>): BoundingBox =
    fitBoundingBox(points, marginDegrees = ENDS_MARGIN_DEGREES)
        ?: BoundingBox(west = 0.0, south = 0.0, east = 0.0, north = 0.0)

/**
 * The box framing a found route's [points] along their shortest longitude arc, or null when empty.
 */
internal fun routeBounds(points: List<GeoPoint>): BoundingBox? = fitBoundingBox(points)

/** About 100 m, as around a lone search result: a street's worth around each end. */
private const val ENDS_MARGIN_DEGREES = 0.001

/**
 * The padding that fits a route into [room], the map a place page leaves in view on a map of [size]:
 * a margin inside it. Without a room yet, the top and the bottom half are left as for search results.
 */
internal fun routeFitPadding(
    room: DpRect?,
    size: DpSize?,
): DpPadding {
    if (room == null || size == null) {
        return DpPadding(left = ROUTE_MARGIN, top = 136.dp, right = ROUTE_MARGIN, bottom = (size?.height ?: 800.dp) / 2)
    }
    // The room's part on the map, and a margin inside it that leaves at least half of it to the route.
    val left = room.left.coerceAtLeast(0.dp)
    val top = room.top.coerceAtLeast(0.dp)
    val right = (size.width - room.right).coerceAtLeast(0.dp)
    val bottom = (size.height - room.bottom).coerceAtLeast(0.dp)
    val across = (size.width - left - right).coerceAtLeast(0.dp)
    val down = (size.height - top - bottom).coerceAtLeast(0.dp)
    val marginAcross = ROUTE_MARGIN.coerceAtMost(across / 4)
    val marginDown = ROUTE_MARGIN.coerceAtMost(down / 4)
    return DpPadding(
        left = left + marginAcross,
        top = top + marginDown,
        right = right + marginAcross,
        bottom = bottom + marginDown,
    )
}

/**
 * Restarts location for the directions open now (just started, waiting for the user's position) and
 * says their position is missing when location is still unavailable after [LocationRetryGrace]
 * ([retryRecovers]). Only for those directions, also once the user changed their mode or swapped
 * them: closed (and maybe opened again) meanwhile, they are others.
 */
internal fun CoroutineScope.retryLocationFor(
    directions: DirectionsController,
    retry: () -> Unit,
    unavailable: Flow<Boolean>,
) {
    // Read now: the retry runs later, after a tap that may have opened other directions.
    val opening = directions.directions.value?.opening
    launch {
        if (retryRecovers(retry, unavailable)) return@launch
        if (opening != null && directions.directions.value?.opening == opening) {
            directions.locationMissing(NoLocationReason.LocationOff)
        }
    }
}

/**
 * Failed full-vehicle-run state that can recover once Offline mode is switched off (excludes 404
 * `NotFound`, where retrying would still find no run).
 */
internal fun failedTransitRunForOfflineRetry(status: RouteStatus?): TransitRunState.Failed? =
    ((status as? RouteStatus.TransitFound)?.tripRun as? TransitRunState.Failed)?.takeUnless { it.notFound }

/**
 * Whether the route (or an open full transit run) is asked for again because Offline mode was
 * switched off: it [wasOn] and is no longer [on], and the open directions say no server was
 * reached ([status]), which in Offline mode means none was asked. A route found, still asked for,
 * or missing for another reason is left alone.
 */
internal fun asksAgainAfterOfflineMode(
    wasOn: Boolean,
    on: Boolean,
    status: RouteStatus?,
): Boolean = wasOn && !on && (status == RouteStatus.Unreachable || failedTransitRunForOfflineRetry(status) != null)

/** Retries either the failed full transit run or the whole route after Offline mode is switched off. */
internal fun retryAfterOfflineMode(
    directions: DirectionsController,
    status: RouteStatus?,
) {
    val failedRun = failedTransitRunForOfflineRetry(status)
    if (failedRun != null) {
        directions.openTransitLegRun(failedRun.leg)
    } else if (status == RouteStatus.Unreachable) {
        directions.retry()
    }
}

/** The directions [StartDirections] opens: to the place [uri] at [to] (its OpenStreetMap element [osm]), or back from it when [reversed]. */
internal data class DirectionsToOpen(
    val uri: String,
    val to: GeoPoint,
    val osm: OsmId?,
    val reversed: Boolean,
)

/**
 * The directions a place picked for the place's own end of the route panel opens, in the stead of
 * the [open] ones: to the [picked] place, the same way round (a swapped route stays swapped). Null
 * for a pick without a point, which no route can go to.
 */
internal fun directionsForPickedPlace(
    picked: PlaceRef,
    open: Directions?,
): DirectionsToOpen? = picked.point?.let { DirectionsToOpen(picked.uri, it, picked.osm, reversed = open?.reversed == true) }

/**
 * The [PlaceRef] to show as a place page for [linkedPlace]: null while opening, for view-only
 * links, or while the link carries route stops being resolved for route planning (so the raw route
 * URL never opens a place page or queries Pinakes/Nexus).
 */
internal fun shownLinkedPlace(linkedPlace: LinkedPlaceState): PlaceRef? =
    linkedPlace.place?.takeIf { !linkedPlace.opening && !it.viewOnly && linkedPlace.route == null }

/**
 * Whether [linkedPlace] is still opening and should show the loading place sheet: while the
 * link is being followed ([LinkedPlaceState.opening]), or while its route stops are being
 * resolved when routing is active ([hasDirections]).
 */
fun isLinkedPlaceOpening(
    linkedPlace: LinkedPlaceState,
    hasDirections: Boolean,
): Boolean = linkedPlace.opening || (hasDirections && linkedPlace.route != null)

/** Resolved destination, start, and stops ready to open in route planning from an incoming link. */
internal data class ResolvedLinkedRoute(
    val destination: PlaceRef,
    val destinationPoint: GeoPoint,
    val origin: RouteStart?,
    val stops: List<RouteStop>,
    val mode: TravelMode?,
    val unresolvedCount: Int,
)

/**
 * Resolves [linkedPlace]'s incoming route stops via [geocode] when a stop carries only text
 * (`query` or `name`), keeping the destination's own `osm` or `geo:` URI rather than any raw
 * route link. Returns `null` when the destination cannot be resolved.
 */
internal suspend fun resolveLinkedRoute(
    linkedPlace: LinkedPlaceState,
    geocode: (suspend (String) -> PlaceRef?)?,
): ResolvedLinkedRoute? {
    val route = linkedPlace.route ?: return null
    val place = linkedPlace.place

    suspend fun resolveStop(stop: LinkStop): Pair<GeoPoint, PlaceRef?>? {
        stop.point?.let { return it to null }
        val q = (stop.query ?: stop.name)?.takeIf { it.isNotBlank() } ?: return null
        val found = geocode?.invoke(q) ?: return null
        val pt = found.point ?: return null
        return pt to found
    }

    val resolvedDest = resolveStop(route.destination) ?: return null
    val destPoint = resolvedDest.first
    val destRef =
        resolvedDest.second ?: PlaceRef(
            uri = place?.osm?.url ?: geoUri(destPoint),
            name = place?.name ?: route.destination.name ?: route.destination.query,
            point = destPoint,
            osm = place?.osm,
            source = place?.source ?: PlaceSource.LinkText,
        )
    var unresolved = 0
    val originStart =
        route.origin?.let { orig ->
            val resolved = resolveStop(orig)
            if (resolved == null) {
                unresolved++
                null
            } else {
                val (pt, ref) = resolved
                RouteStart(
                    placeUri = ref?.uri ?: geoUri(pt),
                    point = pt,
                    name = ref?.title ?: orig.name ?: orig.query ?: formatCoordLabel(pt),
                    osm = ref?.osm,
                )
            }
        }
    val stops =
        route.waypoints.take(MAX_ROUTE_STOPS).mapNotNull { wp ->
            val resolved = resolveStop(wp)
            if (resolved == null) {
                unresolved++
                null
            } else {
                val (pt, ref) = resolved
                RouteStop(
                    placeUri = ref?.uri ?: geoUri(pt),
                    point = pt,
                    name = ref?.title ?: wp.name ?: wp.query ?: formatCoordLabel(pt),
                    osm = ref?.osm,
                )
            }
        }
    return ResolvedLinkedRoute(
        destination = destRef,
        destinationPoint = destPoint,
        origin = originStart,
        stops = stops,
        mode = route.mode?.toRoutingMode(),
        unresolvedCount = unresolved,
    )
}

internal const val ROUTE_LINK_DESTINATION_NOT_FOUND = "Could not find the destination"
internal const val ROUTE_LINK_STOPS_NOT_FOUND = "Could not find one or more stops"

/**
 * Whether closing route planning (`directionsState == null`) should dismiss a currently shown
 * snackbar [message]: true for route-editing notices (such as Undo remove stop), false for
 * incoming-link messages that outlive closing an earlier route.
 */
internal fun shouldDismissSnackbarOnDirectionsClose(message: String?): Boolean =
    message != ROUTE_LINK_DESTINATION_NOT_FOUND &&
        message != ROUTE_LINK_STOPS_NOT_FOUND &&
        message != LinkedPlaces.NOT_A_MAP_LINK

/**
 * Opens an incoming multi-stop/origin route link in route planning once per [LinkedPlaceState.placedAt].
 * Closes active search instead of dropping the link, and records [openedRouteAt] only after stop
 * lookup completes so activity recreation mid-lookup resumes and opens the route.
 */
@Composable
fun IncomingLinkedRouteEffect(
    linkedPlace: LinkedPlaceState,
    searchOpen: Boolean,
    closeSearch: () -> Unit,
    directions: DirectionsController?,
    ready: Boolean,
    geocode: (suspend (String) -> PlaceRef?)?,
    closeLinkedPlace: () -> Unit,
    onResolved: (PlaceRef, GeoPoint, List<RouteStop>, TravelMode?) -> Unit,
    showMessage: suspend (String) -> Unit,
) {
    val messageScope = rememberCoroutineScope()
    val currentShowMessage by rememberUpdatedState(showMessage)
    var openedRouteAt by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(linkedPlace.placedAt, linkedPlace.route, directions, ready) {
        if (linkedPlace.route == null) return@LaunchedEffect
        if (linkedPlace.placedAt == openedRouteAt) return@LaunchedEffect
        val dir = directions ?: return@LaunchedEffect
        if (!ready) return@LaunchedEffect
        if (searchOpen) closeSearch()
        val resolved = resolveLinkedRoute(linkedPlace, geocode)
        openedRouteAt = linkedPlace.placedAt
        closeLinkedPlace()
        if (resolved == null) {
            messageScope.launch { currentShowMessage(ROUTE_LINK_DESTINATION_NOT_FOUND) }
            return@LaunchedEffect
        }
        if (resolved.origin != null) dir.chooseStart(resolved.origin) else dir.clearStart()
        onResolved(resolved.destination, resolved.destinationPoint, resolved.stops, resolved.mode)
        if (resolved.unresolvedCount > 0) {
            messageScope.launch { currentShowMessage(ROUTE_LINK_STOPS_NOT_FOUND) }
        }
    }
}

/**
 * Replaces any tapped place when a linked place opens, and closes non-guiding route planning once
 * per [LinkedPlaceState.placedAt] unless the link came from the active collection or bookmarks map
 * (which stays open for **Add stop**). Saving [handledLinkAt] by [LinkedPlaceState.placedAt] keeps
 * planned routes alive across activity recreation while still closing a restored route if a new
 * external link opens in a fresh process.
 */
@Composable
fun HandleLinkedPlaceEffect(
    linkedPlace: LinkedPlaceState,
    linkOpening: Boolean,
    fromCollection: Boolean,
    directions: DirectionsController?,
    onClearTapped: () -> Unit,
    onNewLink: () -> Unit = {},
) {
    var handledLinkAt by rememberSaveable { mutableLongStateOf(0L) }
    var clearedOpeningGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(linkedPlace.placedAt, linkOpening, linkedPlace.place, linkedPlace.generation, fromCollection) {
        if (!linkOpening && linkedPlace.place == null) return@LaunchedEffect
        onClearTapped()
        val isNewPlace = linkedPlace.placedAt != 0L && linkedPlace.placedAt != handledLinkAt
        val isNewOpening = linkOpening && linkedPlace.generation != clearedOpeningGeneration
        if (isNewOpening || isNewPlace) {
            if (isNewOpening) clearedOpeningGeneration = linkedPlace.generation
            onNewLink()
        }
        if (isNewPlace && !fromCollection && directions?.directions?.value?.guiding != true) {
            directions?.close()
        }
        if (linkedPlace.placedAt != 0L && (!linkedPlace.opening || linkedPlace.place != null || linkedPlace.route != null)) {
            handledLinkAt = linkedPlace.placedAt
        }
    }
}
