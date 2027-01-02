package to.pubky.maps.map

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.location.LocationMeasurement
import org.maplibre.compose.location.LocationPermission
import org.maplibre.compose.location.LocationState
import org.maplibre.compose.location.LocationTrackingStatus
import org.maplibre.compose.location.rememberSystemSettingsLauncher
import org.maplibre.compose.map.MapState
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.extensions.inMeters
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.place.placeTimeZone
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceBackground
import to.pubky.maps.routing.GuidanceHazardReportUi
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.GuidedPlaceCardUi
import to.pubky.maps.routing.KeepScreenOn
import to.pubky.maps.routing.Route
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.Speaker
import to.pubky.maps.routing.TransitStepKind
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.VoiceQueryInput
import to.pubky.maps.routing.hasArrived
import to.pubky.maps.routing.metersBetween
import to.pubky.maps.routing.rememberGuidanceVibrator
import to.pubky.maps.routing.rememberSpeaker
import to.pubky.maps.routing.speakGuidance
import to.pubky.maps.routing.transitGuidanceArrivalText
import to.pubky.maps.routing.vibrateGuidance
import to.pubky.maps.search.AlongRouteController
import to.pubky.maps.search.AlongRouteSearch
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.alongRoutePlaceTitle
import to.pubky.maps.search.formatDistance
import to.pubky.maps.search.geoPointOrNull
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.SidePanelMinWidth
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.sidePanelWidth
import to.pubky.maps.ui.unbrokenFact
import to.pubky.maps.write.HazardKind
import to.pubky.maps.write.HazardReportPhase
import to.pubky.maps.write.TypedDraft
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.canPost
import to.pubky.maps.write.frozenTrim
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant

/** How often the arrival time is worked out again when no new position came. */
private const val ARRIVAL_TICK_MS = 15_000L

/** How often live transit delays and platform updates are fetched while a trip is open or followed. */
private const val LIVE_TRANSIT_POLL_MS = 60_000L

/** The zoom the map follows the user at while a route guides them: a few streets ahead, as Google Maps' navigation. */
internal const val GUIDANCE_ZOOM = 17.0

private const val TRANSIT_WALK_ZOOM = 16.0
private const val TRANSIT_RIDE_ZOOM = 14.5
private const val TRANSIT_FOLLOW_PADDING = 0.14f

/**
 * Where the user is put on the map while it follows them, as a share of its height kept above them:
 * low on the screen, so most of the map is the way ahead.
 */
private const val GUIDANCE_ROOM_AHEAD = 0.4f

/**
 * Remembers one [AlongRouteController] shared between planned-route overnight search and live
 * guidance, keeping its results synced with saved vehicle settings.
 */
@Composable
internal fun rememberAlongRouteController(
    alongRouteSearch: AlongRouteSearch?,
    directions: DirectionsController,
): AlongRouteController? {
    val scope = rememberCoroutineScope()
    val controller =
        remember(alongRouteSearch, directions, scope) {
            alongRouteSearch?.let { AlongRouteController(it, directions::detourSeconds, scope, directions::detourSecondsFrom) }
        }
    AlongRouteVehicleSyncEffect(controller, directions)
    return controller
}

/** Whether planned-route along-route search may remain open for [open] on [shownUri]. */
internal fun plannedAlongSearchStaysOpen(
    open: Directions?,
    shownUri: String?,
    choosingEnd: RouteEndChoice?,
    pickingMapEnd: RouteEndChoice?,
): Boolean =
    open != null &&
        !open.guiding &&
        open.mode != TravelMode.Transit &&
        open.canAddStop &&
        open.status is RouteStatus.Found &&
        open.placeUri == shownUri &&
        choosingEnd == null &&
        pickingMapEnd == null

/**
 * Planned-route **Overnight near 20:00** search while not guiding: closes when another screen or
 * mode takes over, frames the 20:00 stretch pins on the map, and inserts picked stops into the
 * planned route in route order. Null when closed or while guiding.
 */
@Composable
internal fun rememberPlannedAlongRouteSearch(
    directions: DirectionsController,
    open: Directions?,
    shownUri: String?,
    choosingEnd: RouteEndChoice?,
    pickingMapEnd: RouteEndChoice?,
    alongController: AlongRouteController?,
    mapState: MapState,
    zonesVersion: StateFlow<Int> = PlaceTimeZones.version,
): GuidanceSearchUi? {
    val alongState = alongController?.state?.collectAsStateWithLifecycle()?.value
    val guiding = open?.guiding == true
    val shouldStayOpen = plannedAlongSearchStaysOpen(open, shownUri, choosingEnd, pickingMapEnd)
    val currentRoute = (open?.status as? RouteStatus.Found)?.route
    val staleRoute =
        alongState?.open == true &&
            alongState.forPlannedRoute &&
            !alongState.loading &&
            alongState.searchedRoute != null &&
            currentRoute != alongState.searchedRoute
    val stateForPlanned = alongState?.takeIf { !guiding && it.forPlannedRoute && !staleRoute }
    LaunchedEffect(alongState?.open, alongState?.forPlannedRoute, shouldStayOpen, staleRoute) {
        if (alongState?.open == true && alongState.forPlannedRoute && (!shouldStayOpen || staleRoute)) {
            alongController.close()
        }
    }
    val layoutDirection = LocalLayoutDirection.current
    val viewportSize by remember(mapState) { derivedStateOf { mapState.viewport?.size } }
    val currentOpen by rememberUpdatedState(open)
    AlongRouteCameraEffects(
        alongState = stateForPlanned,
        routePosition = {
            val latest = currentOpen
            (latest?.status as? RouteStatus.Found)?.route?.points?.firstOrNull()
                ?: if (latest?.reversed == true) latest.place else latest?.origin
        },
        viewportSize = viewportSize,
        layoutDirection = layoutDirection,
        currentZoom = { mapState.cameraPosition.zoom },
        recenterTick = 0,
        hasTopBanner = false,
        onFitBounds = { fit ->
            mapState.animateCameraToBounds(
                BoundingBox(
                    west = fit.bounds.west,
                    south = fit.bounds.south,
                    east = fit.bounds.east,
                    north = fit.bounds.north,
                ),
                CameraFit(
                    cameraPadding = DpPadding(),
                    fitPadding = DpPadding(left = fit.left, top = fit.top, right = fit.right, bottom = fit.bottom),
                ),
                Motion.cameraToFit,
            )
        },
        onFocusPlace = { focus ->
            mapState.animateCamera(
                CameraUpdate(
                    center = Position(longitude = focus.center.lon, latitude = focus.center.lat),
                    zoom = focus.zoom,
                    padding = DpPadding(left = focus.left, top = focus.top, right = focus.right, bottom = focus.bottom),
                ),
                Motion.cameraToPlace,
            )
        },
    )
    val shownState = stateForPlanned?.takeIf { it.open && it.showingResults } ?: return null
    if (!shouldStayOpen) return null
    val now by remember { minuteClock() }.collectAsStateWithLifecycle(Clock.System.now())
    return rememberAlongRouteSearchUi(
        alongController = alongController,
        alongState = shownState,
        directions = directions,
        voiceInput = null,
        now = now,
        zonesVersion = zonesVersion,
        hasTileSheet = false,
    )
}

/**
 * A route guiding the user ([Directions.guiding]) on the live map: each position goes to
 * [directions] ([DirectionsController.guide]); the map follows the user at [GUIDANCE_ZOOM], turned to
 * the way the route goes ahead of them and with them low on the screen, until they move it away
 * ([GuidanceFollow]; Re-centre follows again); the screen stays on; guidance speaks its prompts ([VoicePrompts]) while
 * [voice] is on and the phone can speak; Back ends the guidance, which turns the map north and takes
 * the room ahead off again. Null while no route guides the user.
 */
@Composable
internal fun rememberGuidance(
    directions: DirectionsController,
    open: Directions?,
    placeName: String,
    locationState: LocationState,
    mapState: MapState,
    moves: CameraMoves,
    voice: Boolean = true,
    onVoiceChange: (Boolean) -> Unit = {},
    offlineMode: Boolean = false,
    alongRouteSearch: AlongRouteSearch? = null,
    sharedAlongController: AlongRouteController? = null,
    voiceInput: VoiceQueryInput? = null,
    guidedTappedPlace: PlaceRef? = null,
    onClearGuidedTappedPlace: () -> Unit = {},
    snackbarHostState: SnackbarHostState? = null,
    zonesVersion: StateFlow<Int> = PlaceTimeZones.version,
    guidanceBackground: GuidanceBackground? = null,
    writes: WriteController? = null,
    typedPosts: Boolean = false,
    typedPostsGrant: TypedPostsGrant = TypedPostsGrant.Unknown,
    allowSpeedCameraHazards: Boolean = false,
    allowPoliceHazards: Boolean = false,
): GuidanceUi? {
    val guiding = open?.guiding == true
    val arrived = open?.hasArrived == true
    val isTransit = open?.mode == TravelMode.Transit
    val tripPageOpen = (open?.status as? RouteStatus.TransitFound)?.tripPageOpen == true
    val pollLiveTransit = isTransit && (guiding || tripPageOpen) && !offlineMode
    rememberTransitLivePoll(directions, pollLiveTransit)
    LaunchedEffect(open?.stopNotice?.id) {
        val notice = open?.stopNotice ?: return@LaunchedEffect
        snackbarHostState?.showOnly(notice.text)
    }
    val alongController = sharedAlongController ?: rememberAlongRouteController(alongRouteSearch, directions)
    val alongState = alongController?.state?.collectAsStateWithLifecycle()?.value
    val guidedAlongState = alongState?.takeIf { guiding && !it.forPlannedRoute }
    val bgLocationActive = guidanceBackground?.locationActive?.collectAsStateWithLifecycle()?.value ?: false
    val bgSpeechOwned = guidanceBackground?.speechOwned?.collectAsStateWithLifecycle()?.value ?: false
    val bgSpeakerAvailable = guidanceBackground?.speakerAvailable?.collectAsStateWithLifecycle()?.value
    val useInUiSpeaker = guiding && !arrived && !bgSpeechOwned
    // The speech engine only while guiding without a background speaker: it starts with Start and stops with End.
    val speaker = if (useInUiSpeaker) rememberSpeaker() else null
    val liveSpeakerAvailable = if (bgSpeechOwned) (bgSpeakerAvailable == true) else (speaker != null)
    var arrivedSpeakerAvailable by remember(guiding) { mutableStateOf(false) }
    if (!arrived) arrivedSpeakerAvailable = liveSpeakerAvailable
    val voiceAvailable = if (arrived) (liveSpeakerAvailable || arrivedSpeakerAvailable) else liveSpeakerAvailable
    GuidanceSpeechEffect(
        directions = directions,
        useInUiSpeaker = useInUiSpeaker,
        speaker = speaker,
        voice = voice,
        distanceUnit = currentDistanceUnit,
    )
    // The vibrations, voice or no voice: at a turn and on arrival, as the phone's vibration setting allows.
    // Held before guiding starts, so a first turn right at the start finds it there.
    GuidanceVibrationEffect(directions)
    val positions = remember(directions) { directions.directions.mapNotNull { it?.position } }
    val followingState =
        rememberGuidanceFollowingState(
            guiding = guiding,
            alongState = guidedAlongState,
            hasTappedPlace = guidedTappedPlace != null,
            positions = positions,
            cameraKey = mapState,
            readCamera = {
                GuidedCamera(
                    mapState.cameraPosition,
                    mapState.cameraMoveReason == CameraMoveReason.Gesture,
                    mapState.isCameraMoving,
                )
            },
        )
    val layoutDirection = LocalLayoutDirection.current
    val viewportSize by remember(mapState) { derivedStateOf { mapState.viewport?.size } }
    var guided by remember { mutableStateOf(false) }
    val currentOpen by rememberUpdatedState(open)
    AlongRouteCameraEffects(
        alongState = guidedAlongState,
        routePosition = { currentOpen?.position },
        viewportSize = viewportSize,
        layoutDirection = layoutDirection,
        currentZoom = { mapState.cameraPosition.zoom },
        recenterTick = followingState.recenterAlongTick,
        onFitBounds = { fit ->
            followingState.onResultsCameraMove()
            mapState.animateCameraToBounds(
                BoundingBox(
                    west = fit.bounds.west,
                    south = fit.bounds.south,
                    east = fit.bounds.east,
                    north = fit.bounds.north,
                ),
                CameraFit(
                    cameraPadding = DpPadding(),
                    fitPadding = DpPadding(left = fit.left, top = fit.top, right = fit.right, bottom = fit.bottom),
                ),
                Motion.cameraToFit,
            )
        },
        onFocusPlace = { focus ->
            followingState.onResultsCameraMove()
            mapState.animateCamera(
                CameraUpdate(
                    center = Position(longitude = focus.center.lon, latitude = focus.center.lat),
                    zoom = focus.zoom,
                    padding = DpPadding(left = focus.left, top = focus.top, right = focus.right, bottom = focus.bottom),
                ),
                Motion.cameraToPlace,
            )
        },
    )
    LaunchedEffect(guiding) {
        if (guiding) {
            guided = true
            moves.stopFollowing()
        } else {
            if (guided) {
                guided = false
                // The room ahead at once: an animation cut short (a gesture, a place a link opened) would
                // leave some of it, and it would move every later fit and centring off the map's middle.
                mapState.setCameraPosition(mapState.cameraPosition.copy(padding = DpPadding()))
                moves.step(CameraUpdate(bearing = 0.0))
            }
        }
    }
    AlongRouteSearchLifecycleEffect(
        guiding = guiding,
        isTransit = isTransit,
        arrived = arrived,
        open = open,
        alongController = alongController,
        alongState = alongState,
        onClearGuidedTappedPlace = onClearGuidedTappedPlace,
    )
    if (guiding) {
        KeepScreenOn()
        SystemBack { directions.endGuidance() }
    }
    GuidanceLocationCollectionEffect(
        directions = directions,
        locationState = locationState,
        guiding = guiding,
        isTransit = isTransit,
        arrived = arrived,
        bgLocationActive = bgLocationActive,
    )
    LaunchedEffect(directions, followingState.followsNow) {
        if (!followingState.followsNow) return@LaunchedEffect
        directions.directions
            .map { d ->
                d?.position?.let { pos ->
                    val isTransit = d.mode == TravelMode.Transit
                    val zoom =
                        if (!isTransit) {
                            GUIDANCE_ZOOM
                        } else if (d.transitProgress?.kind == TransitStepKind.Walk) {
                            TRANSIT_WALK_ZOOM
                        } else {
                            TRANSIT_RIDE_ZOOM
                        }
                    val bearing = if (isTransit) 0.0 else (d.progress?.ahead ?: mapState.cameraPosition.bearing)
                    Triple(pos, zoom, bearing to isTransit)
                }
            }.filterNotNull()
            .distinctUntilChanged()
            .collectLatest { (at, zoom, bearingAndTransit) ->
                val (bearing, isTransit) = bearingAndTransit
                val height = mapState.viewport?.size?.height
                val padding =
                    if (isTransit) {
                        height?.let { DpPadding(top = it * TRANSIT_FOLLOW_PADDING, bottom = it * TRANSIT_FOLLOW_PADDING) }
                            ?: mapState.cameraPosition.padding
                    } else {
                        DpPadding(
                            top = height?.times(GUIDANCE_ROOM_AHEAD) ?: mapState.cameraPosition.padding.calculateTopPadding(),
                        )
                    }
                // Each fix eases the map along, as a move to a place in view.
                mapState.animateCamera(
                    CameraUpdate(
                        center = Position(longitude = at.lon, latitude = at.lat),
                        zoom = zoom,
                        bearing = bearing,
                        padding = padding,
                    ),
                    Motion.cameraToPlace,
                )
            }
    }
    // Also while the user stands still (at a light or on a train): the arrival and transit progress tick with the clock.
    val now = rememberTransitArrivalNow(directions, guiding)
    if (open == null || !open.guiding) return null
    val trouble = rememberGuidancePositionTrouble(open)
    val settings = rememberSystemSettingsLauncher()
    val transitFound = open.status as? RouteStatus.TransitFound
    val arrival =
        if (transitFound != null) {
            transitGuidanceArrivalText(open)
        } else {
            rememberGuidanceArrival(open, now, zonesVersion)
        }
    val unit = currentDistanceUnit
    val guidedPlaceUi =
        if (isTransit) {
            null
        } else {
            guidedTappedPlace?.let { tappedPlace ->
                val point = tappedPlace.point
                val detail = guidedPlaceDetailText(tappedPlace, open.position, unit)
                GuidedPlaceCardUi(
                    name = tappedPlace.title,
                    detail = detail,
                    canAddStop = open.canAddGuidedStop && point != null,
                    onAddStop = {
                        if (point != null) {
                            directions.addNextStop(RouteStop(tappedPlace.uri, point, tappedPlace.title, tappedPlace.osm))
                        }
                        onClearGuidedTappedPlace()
                    },
                    onClose = onClearGuidedTappedPlace,
                )
            }
        }
    val alongSearchUi =
        if (!isTransit && alongController != null && guidedAlongState != null) {
            rememberAlongRouteSearchUi(
                alongController = alongController,
                alongState = guidedAlongState,
                directions = directions,
                voiceInput = voiceInput,
                now = now,
            )
        } else {
            null
        }
    val hazardHost =
        rememberGuidanceHazardReport(
            guiding = guiding,
            isTransit = isTransit,
            arrived = arrived,
            writes = writes,
            typedPosts = typedPosts,
            typedPostsGrant = typedPostsGrant,
            allowSpeedCameraHazards = allowSpeedCameraHazards,
            allowPoliceHazards = allowPoliceHazards,
            readSpot = { hazardSpot(open, trouble, directions.lastMeasuredFix()) },
        )
    return GuidanceUi(
        directions = open,
        placeName = placeName,
        arrival = arrival,
        following = followingState.following,
        onRecenter = followingState.onRecenter,
        onRouteAgain = {
            if (open.mode == TravelMode.Transit) {
                directions.replanTransit()
            } else {
                guidanceRouteAgainPosition(open, locationState.lastLocation?.point)?.let(directions::routeAgainFrom)
            }
        },
        onEnd = directions::endGuidance,
        voice = voice.takeIf { voiceAvailable },
        onVoiceChange = onVoiceChange,
        now = now,
        onSearchAlongRoute =
            if (alongController != null && open.canAddGuidedStop && !arrived) {
                {
                    onClearGuidedTappedPlace()
                    alongController.open()
                }
            } else {
                null
            },
        onSkipNextStop = if (!isTransit && open.stopsAhead.isNotEmpty()) directions::skipNextStop else null,
        onRemoveStop = if (!isTransit && open.stopsAhead.isNotEmpty()) directions::removeGuidedStop else null,
        guidedPlace = guidedPlaceUi,
        alongRouteSearch = alongSearchUi,
        positionTrouble = trouble,
        onFixPosition =
            when (trouble) {
                PositionTrouble.Approximate, PositionTrouble.AccessOff -> {
                    if (settings.canOpenApplicationSettings) ({ settings.openApplicationSettings() }) else null
                }

                PositionTrouble.LocationOff -> {
                    if (settings.canOpenLocationServicesSettings) ({ settings.openLocationServicesSettings() }) else null
                }

                PositionTrouble.TunnelEstimated, PositionTrouble.NoSignal, null -> {
                    null
                }
            },
        onReportHazard = hazardHost.onOpen,
        reportHazard = hazardHost.card,
    )
}

data class GuidanceHazardReportHost(
    val card: GuidanceHazardReportUi?,
    val onOpen: (() -> Unit)?,
)

/**
 * State and callbacks for the in-drive hazard report card: keeps the open step, coordinates,
 * kind, note, and submission status across activity recreations.
 */
@Composable
fun rememberGuidanceHazardReport(
    guiding: Boolean,
    isTransit: Boolean,
    arrived: Boolean,
    writes: WriteController?,
    typedPosts: Boolean,
    typedPostsGrant: TypedPostsGrant,
    allowSpeedCameraHazards: Boolean,
    allowPoliceHazards: Boolean,
    readSpot: () -> HazardSpot,
): GuidanceHazardReportHost {
    var reportingHazard by rememberSaveable { mutableStateOf(false) }
    var pickedHazard by rememberSaveable { mutableStateOf<HazardKind?>(null) }
    var selectingOtherHazard by rememberSaveable { mutableStateOf(false) }
    var hazardNote by rememberSaveable { mutableStateOf("") }
    var hazardPointLat by rememberSaveable { mutableStateOf<Double?>(null) }
    var hazardPointLon by rememberSaveable { mutableStateOf<Double?>(null) }
    val hazardPoint =
        if (hazardPointLat != null && hazardPointLon != null) {
            geoPointOrNull(hazardPointLat!!, hazardPointLon!!)
        } else {
            null
        }
    var hazardHeading by rememberSaveable { mutableStateOf<Int?>(null) }
    var hazardUnavailable by rememberSaveable { mutableStateOf<String?>(null) }
    var hazardPostId by rememberSaveable { mutableStateOf<Long?>(null) }
    var hazardError by rememberSaveable { mutableStateOf<String?>(null) }
    val ownState = writes?.own?.collectAsStateWithLifecycle()?.value
    val hazardReportState = writes?.hazardReport?.collectAsStateWithLifecycle()?.value
    val trackedHazardReport =
        hazardPostId?.let { id ->
            (hazardReportState?.takeIf { it.id == id } ?: writes?.hazardReport?.value?.takeIf { it.id == id })
        }
    val hazardPosting =
        trackedHazardReport?.phase == HazardReportPhase.Sending ||
            trackedHazardReport?.phase == HazardReportPhase.Sent
    val canPostHazard = canPostHazard(ownState?.viewer, typedPostsGrant)
    val canOfferHazardReport = writes != null && offersHazardReport(typedPosts, isTransit, arrived, canPostHazard)
    val closeHazardReport = {
        hazardPostId?.let { writes?.clearHazardReport(it) }
        hazardPostId = null
        reportingHazard = false
        pickedHazard = null
        selectingOtherHazard = false
        hazardNote = ""
        hazardPointLat = null
        hazardPointLon = null
        hazardHeading = null
        hazardUnavailable = null
        hazardError = null
    }
    // A sign-out while the card is open keeps it, and its last step says why nothing can be sent.
    val canKeepHazardReport = typedPosts && !isTransit && !arrived && writes != null
    LaunchedEffect(canKeepHazardReport, guiding) {
        if (!canKeepHazardReport || !guiding) {
            closeHazardReport()
        }
    }
    LaunchedEffect(hazardPostId, hazardReportState, writes) {
        val id = hazardPostId ?: return@LaunchedEffect
        val tracked =
            hazardReportState?.takeIf { it.id == id }
                ?: writes?.hazardReport?.value?.takeIf { it.id == id }
        if (tracked == null) {
            hazardPostId = null
            return@LaunchedEffect
        }
        when (tracked.phase) {
            HazardReportPhase.Sending -> {}

            HazardReportPhase.Sent -> {
                writes?.clearHazardReport(id)
                closeHazardReport()
            }

            HazardReportPhase.Failed -> {
                writes?.clearHazardReport(id)
                hazardPostId = null
                hazardError = "Could not post the hazard right now."
            }
        }
    }
    LaunchedEffect(allowSpeedCameraHazards, allowPoliceHazards, pickedHazard, hazardPosting) {
        val current = pickedHazard ?: return@LaunchedEffect
        if (!hazardPosting && !current.isAllowed(allowSpeedCameraHazards, allowPoliceHazards)) {
            pickedHazard = null
        }
    }
    val reportHazardUi =
        if (canKeepHazardReport && reportingHazard && (hazardPoint != null || hazardUnavailable != null)) {
            val allowedKinds = HazardKind.visibleFor(allowSpeedCameraHazards, allowPoliceHazards)
            GuidanceHazardReportUi(
                point = hazardPoint,
                unavailable = hazardUnavailable,
                heading = hazardHeading,
                allowedKinds = allowedKinds,
                picked = pickedHazard,
                selectingOther = selectingOtherHazard,
                note = hazardNote,
                canPost = canPostHazard,
                posting = hazardPosting,
                postError = hazardError,
                onPickKind = { kind ->
                    if (!hazardPosting && hazardPostId == null) {
                        hazardError = null
                        if (kind == HazardKind.Other) {
                            selectingOtherHazard = true
                            pickedHazard = null
                        } else {
                            selectingOtherHazard = false
                            hazardNote = ""
                            pickedHazard = kind
                        }
                    }
                },
                onNoteChange = {
                    if (!hazardPosting && hazardPostId == null) {
                        hazardError = null
                        hazardNote = it
                    }
                },
                onConfirmOther = {
                    if (!hazardPosting && hazardPostId == null) {
                        val cleanNote = frozenTrim(hazardNote)
                        if (cleanNote.isNotEmpty() && TypedDraft.Hazard(HazardKind.Other, hazardHeading, cleanNote).canPost()) {
                            hazardError = null
                            pickedHazard = HazardKind.Other
                        }
                    }
                },
                onBackToPicker = {
                    if (!hazardPosting && hazardPostId == null) {
                        hazardError = null
                        pickedHazard = null
                    }
                },
                onPost = post@{
                    val picked = pickedHazard ?: return@post
                    val pt = hazardPoint ?: return@post
                    if (hazardPosting || hazardPostId != null || !canPostHazard) return@post
                    // The switches may have changed since the kind was picked (Settings on a second screen).
                    if (!picked.isAllowed(allowSpeedCameraHazards, allowPoliceHazards)) {
                        pickedHazard = null
                        return@post
                    }
                    val draft = TypedDraft.Hazard(picked, hazardHeading, frozenTrim(hazardNote).ifEmpty { null })
                    if (!draft.canPost()) {
                        hazardError = "Check the hazard details and try again."
                        return@post
                    }
                    hazardError = null
                    hazardPostId = writes.submitHazardReport(hazardReportTarget(pt), draft)
                },
                onDismiss = { if (!hazardPosting && hazardPostId == null) closeHazardReport() },
            )
        } else {
            null
        }
    val onOpen =
        if (canOfferHazardReport && reportHazardUi == null) {
            {
                hazardPostId?.let { writes.clearHazardReport(it) }
                hazardPostId = null
                // Only a fresh measured position; otherwise the card says why it isn't possible now.
                when (val spot = readSpot()) {
                    is HazardSpot.At -> {
                        hazardPointLat = spot.point.lat
                        hazardPointLon = spot.point.lon
                        hazardHeading = spot.heading
                        hazardUnavailable = null
                    }

                    is HazardSpot.Unavailable -> {
                        hazardPointLat = null
                        hazardPointLon = null
                        hazardHeading = null
                        hazardUnavailable = spot.reason
                    }
                }
                pickedHazard = null
                selectingOtherHazard = false
                hazardNote = ""
                hazardError = null
                reportingHazard = true
            }
        } else {
            null
        }
    return GuidanceHazardReportHost(card = reportHazardUi, onOpen = onOpen)
}

/** Supporting line on the guided tapped-place card ("Café · Napfgasse 4, 8001 Zürich · 180 m"). */
fun guidedPlaceDetailText(
    place: PlaceRef,
    userPosition: GeoPoint?,
    unit: DistanceUnit,
): String? {
    val distance =
        userPosition
            ?.let { pos -> place.point?.let { pt -> unbrokenFact(formatDistance(metersBetween(pos, pt), unit)) } }
    return factsLine(
        place.category?.takeIf { it.isNotBlank() && it != place.title },
        place.address ?: place.locality,
        distance,
    ).ifEmpty { null }
}

/** Chooses the current position for **Find a new route**, preferring the background service's latest real fix. */
internal fun guidanceRouteAgainPosition(
    open: Directions,
    uiLastLocation: GeoPoint?,
): GeoPoint? = (if (open.positionEstimated) open.realPosition else open.position) ?: uiLastLocation

/**
 * The time guidance names in its bar: at the route's end, when the user first came there
 * ([Directions.arrivedAt]); before, [now] and the time left at this pace; null while their place on
 * the route is not known.
 */
internal fun guidanceArrival(
    directions: Directions,
    now: Instant,
): Instant? {
    val progress = directions.progress ?: return null
    return if (progress.arrived) directions.arrivedAt else now.plus(progress.secondsLeft.seconds)
}

/** "14:32": the clock time at [at] in [zone], as the app's other times read. */
internal fun arrivalText(
    at: Instant,
    zone: TimeZone,
): String {
    val time = at.toLocalDateTime(zone).time
    return "${time.hour.toString().padStart(2, '0')}:${time.minute.toString().padStart(2, '0')}"
}

internal fun Directions.destinationPoint(route: Route? = (status as? RouteStatus.Found)?.route): GeoPoint? =
    if (reversed) from?.point ?: position ?: route?.points?.lastOrNull() else place

/** Time zone for an arrival at [destination] from bundled offline boundaries, else [phoneZone]. */
internal fun routeArrivalZone(
    destination: GeoPoint?,
    phoneZone: TimeZone = TimeZone.currentSystemDefault(),
): TimeZone = destination?.let(::placeTimeZone) ?: phoneZone

internal fun plannedRouteArrival(
    directions: Directions,
    route: Route,
    departure: Instant,
    phoneZone: TimeZone = TimeZone.currentSystemDefault(),
): String = arrivalText(departure.plus(route.seconds.seconds), routeArrivalZone(directions.destinationPoint(route), phoneZone))

internal fun plannedLegArrivals(
    directions: Directions,
    route: Route,
    departure: Instant,
    phoneZone: TimeZone = TimeZone.currentSystemDefault(),
): List<String> {
    if (route.legs.size <= 1) return emptyList()
    val dest = directions.destinationPoint(route)
    val hasPerLegTargets = route.legs.size == directions.stops.size + 1
    var elapsed = 0.0
    return route.legs.mapIndexed { index, leg ->
        elapsed += leg.seconds
        val target = if (hasPerLegTargets) directions.stops.getOrNull(index)?.point ?: dest else dest
        arrivalText(departure.plus(elapsed.seconds), routeArrivalZone(target, phoneZone))
    }
}

internal fun guidanceArrivalText(
    directions: Directions,
    now: Instant,
    phoneZone: TimeZone = TimeZone.currentSystemDefault(),
): String? = guidanceArrival(directions, now)?.let { arrivalText(it, routeArrivalZone(directions.destinationPoint(), phoneZone)) }

@Composable
internal fun rememberRouteTimeZoneVersion(
    active: Boolean,
    zonesVersion: StateFlow<Int> = PlaceTimeZones.version,
): Int {
    LaunchedEffect(active) { if (active) PlaceTimeZones.ensureLoaded() }
    val tzVersion by zonesVersion.collectAsStateWithLifecycle()
    return tzVersion
}

/** Computes and updates the active guidance bar arrival time as [zonesVersion] changes. */
@Composable
fun rememberGuidanceArrival(
    open: Directions,
    now: Instant,
    zonesVersion: StateFlow<Int> = PlaceTimeZones.version,
    phoneZone: TimeZone = TimeZone.currentSystemDefault(),
): String? {
    val tzVersion = rememberRouteTimeZoneVersion(active = open.guiding, zonesVersion = zonesVersion)
    return remember(open, now, tzVersion, phoneZone) { guidanceArrivalText(open, now, phoneZone) }
}

/** Computes and updates planned route and per-leg arrival times as [zonesVersion] changes. */
@Composable
fun rememberPlannedArrivals(
    directionsState: Directions?,
    foundRoute: RouteStatus.Found?,
    clockInstant: Instant?,
    zonesVersion: StateFlow<Int> = PlaceTimeZones.version,
    phoneZone: TimeZone = TimeZone.currentSystemDefault(),
): Pair<String?, List<String>> {
    val tzVersion = rememberRouteTimeZoneVersion(active = directionsState != null, zonesVersion = zonesVersion)
    return remember(directionsState, foundRoute, clockInstant, tzVersion, phoneZone) {
        if (directionsState != null && foundRoute != null && clockInstant != null) {
            plannedRouteArrival(directionsState, foundRoute.route, clockInstant, phoneZone) to
                plannedLegArrivals(directionsState, foundRoute.route, clockInstant, phoneZone)
        } else {
            null to emptyList()
        }
    }
}

private val LocationMeasurement.point: GeoPoint? get() = position.toGeoPointOrNull()

private val LocationMeasurement.accuracyMeters: Double? get() = guidanceAccuracyMeters(horizontalAccuracy?.inMeters)

/** Returns [meters] when finite and non-negative, or null for corrupt sensor accuracy readings. */
fun guidanceAccuracyMeters(meters: Double?): Double? = meters?.takeIf { it.isFinite() && it >= 0.0 }

/**
 * Polls live transit updates only while [active] and [started] (lifecycle at least `STARTED`),
 * refreshing at once on return when the last answer is older than [intervalMs].
 */
@Composable
fun rememberTransitLivePoll(
    directions: DirectionsController,
    active: Boolean,
    intervalMs: Long = LIVE_TRANSIT_POLL_MS,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val activeNow by rememberUpdatedState(active)
    LaunchedEffect(directions, lifecycle, intervalMs) {
        pollLiveTransit(
            active = snapshotFlow { activeNow },
            started = lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) },
            intervalMs = intervalMs,
            lastAnswerAgeMs = directions::transitAnswerAgeMs,
            refresh = directions::refreshTransitLive,
        )
    }
}

/**
 * Ticks the clock and [DirectionsController.tickTransit] while [guiding] and the lifecycle is at
 * least `STARTED`, ticking at once when returning from the background or another screen.
 */
@Composable
fun rememberTransitArrivalNow(
    directions: DirectionsController,
    guiding: Boolean,
    intervalMs: Long = ARRIVAL_TICK_MS,
    clock: Clock = Clock.System,
): Instant {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val now by produceState(clock.now(), directions, guiding, lifecycle, intervalMs, clock) {
        value = clock.now()
        if (!guiding) return@produceState
        pollTransitTicks(
            started = lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) },
            intervalMs = intervalMs,
            now = clock::now,
            onTick = { tick ->
                value = tick
                directions.tickTransit(tick)
            },
        )
    }
    return now
}

internal suspend fun pollLiveTransit(
    active: Flow<Boolean>,
    started: Flow<Boolean>,
    intervalMs: Long = LIVE_TRANSIT_POLL_MS,
    lastAnswerAgeMs: () -> Long? = { null },
    refresh: suspend () -> Unit,
) {
    combine(active, started, ::Pair)
        .distinctUntilChanged()
        .collectLatest { (isActive, onScreen) ->
            if (!isActive || !onScreen) return@collectLatest
            val remaining = lastAnswerAgeMs()?.let { (intervalMs - it).coerceAtLeast(0L) } ?: intervalMs
            if (remaining > 0L) delay(remaining)
            while (true) {
                refresh()
                delay(intervalMs)
            }
        }
}

private const val ALONG_ROUTE_SELECT_MIN_ZOOM = 13.0

internal fun alongRouteFitPadding(
    size: DpSize?,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    hasTopBanner: Boolean = true,
): DpPadding =
    if (size != null && size.width >= SidePanelMinWidth) {
        val panel = (sidePanelWidth(size.width) + 48.dp).coerceAtMost(size.width * 0.55f)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val vertical = 48.dp.coerceAtMost(size.height * 0.18f)
        val edge = 48.dp.coerceAtMost(size.width * 0.12f)
        DpPadding(
            left = if (rtl) edge else panel,
            top = vertical,
            right = if (rtl) panel else edge,
            bottom = vertical,
        )
    } else {
        val h = size?.height ?: 800.dp
        val w = size?.width ?: 412.dp
        val horizontal = 48.dp.coerceAtMost(w * 0.15f)
        val topReserve = if (hasTopBanner) 156.dp.coerceAtMost(h * 0.24f) else 48.dp.coerceAtMost(h * 0.14f)
        val bottomReserve = (h * 0.44f).coerceIn(280.dp, 400.dp).coerceAtMost(h * 0.50f)
        DpPadding(left = horizontal, top = topReserve, right = horizontal, bottom = bottomReserve)
    }

internal fun alongRouteFocusPadding(
    size: DpSize?,
    layoutDirection: LayoutDirection = LayoutDirection.Ltr,
    hasTopBanner: Boolean = true,
): DpPadding =
    if (size != null && size.width >= SidePanelMinWidth) {
        val panel = (sidePanelWidth(size.width) + 24.dp).coerceAtMost(size.width * 0.55f)
        val rtl = layoutDirection == LayoutDirection.Rtl
        val vertical = 24.dp.coerceAtMost(size.height * 0.18f)
        val edge = 24.dp.coerceAtMost(size.width * 0.12f)
        DpPadding(
            left = if (rtl) edge else panel,
            top = vertical,
            right = if (rtl) panel else edge,
            bottom = vertical,
        )
    } else {
        val h = size?.height ?: 800.dp
        val w = size?.width ?: 412.dp
        val horizontal = 24.dp.coerceAtMost(w * 0.15f)
        val topReserve = if (hasTopBanner) 136.dp.coerceAtMost(h * 0.24f) else 48.dp.coerceAtMost(h * 0.14f)
        val bottomReserve = (h * 0.36f).coerceIn(220.dp, 340.dp).coerceAtMost(h * 0.50f)
        DpPadding(left = horizontal, top = topReserve, right = horizontal, bottom = bottomReserve)
    }

/** Re-runs or re-orders open along-route results when the saved vehicle dimensions or fuel change. */
@Composable
fun AlongRouteVehicleSyncEffect(
    alongController: AlongRouteController?,
    directions: DirectionsController,
) {
    val vehicleSize by directions.vehicleSize.collectAsStateWithLifecycle()
    val vehicleFuel by directions.vehicleFuelKey.collectAsStateWithLifecycle()
    LaunchedEffect(alongController, vehicleSize, vehicleFuel) {
        alongController?.onVehicleChanged()
    }
}

/**
 * Closes active along-route search on arrival, transit switch, or guidance end, and re-runs an
 * open results search when the guided road route changes (reroute or Route again).
 */
@Composable
fun AlongRouteSearchLifecycleEffect(
    guiding: Boolean,
    isTransit: Boolean,
    arrived: Boolean,
    open: Directions?,
    alongController: AlongRouteController?,
    alongState: AlongRouteState?,
    onClearGuidedTappedPlace: () -> Unit,
) {
    val guidedRoute = (open?.status as? RouteStatus.Found)?.route
    val latestOpen by rememberUpdatedState(open)
    val latestAlongState by rememberUpdatedState(alongState)
    var searchRoute by remember { mutableStateOf<Route?>(null) }
    var wasGuiding by remember { mutableStateOf(guiding) }
    LaunchedEffect(guiding, isTransit, arrived) {
        if ((wasGuiding && !guiding) || (guiding && (isTransit || arrived))) {
            alongController?.close()
            onClearGuidedTappedPlace()
            searchRoute = null
        } else if (!guiding) {
            onClearGuidedTappedPlace()
            searchRoute = null
        }
        wasGuiding = guiding
    }
    LaunchedEffect(guiding, isTransit, arrived, guidedRoute, alongState?.open) {
        if (!guiding || isTransit || arrived || alongController == null) {
            searchRoute = null
            return@LaunchedEffect
        }
        val currentSearch = latestAlongState
        if (currentSearch == null || !currentSearch.open) {
            searchRoute = null
            return@LaunchedEffect
        }
        val previousRoute = searchRoute
        searchRoute = guidedRoute
        if (previousRoute != null && guidedRoute != null && guidedRoute != previousRoute && currentSearch.showingResults) {
            val currentOpen = latestOpen ?: return@LaunchedEffect
            when {
                currentSearch.activeTile != null -> {
                    alongController.pickTile(currentSearch.activeTile, currentOpen, preserveFuelFilter = true)
                }

                currentSearch.query.isNotBlank() -> {
                    alongController.searchText(currentSearch.query, currentOpen, preserveFuelFilter = true)
                }

                else -> {
                    alongController.close()
                }
            }
        }
    }
}

/** Bounds and screen padding sent when fitting along-route stop pins into the visible map. */
data class AlongRouteFitTarget(
    val bounds: GeoBox,
    val left: Dp,
    val top: Dp,
    val right: Dp,
    val bottom: Dp,
)

/** Center, zoom, and screen padding sent when focusing a picked along-route station. */
data class AlongRouteFocusTarget(
    val center: GeoPoint,
    val zoom: Double,
    val left: Dp,
    val top: Dp,
    val right: Dp,
    val bottom: Dp,
)

/**
 * Keeps along-route result bounds and picked-station focus synced with shown URIs, orientation/size
 * changes, and Re-centre taps without letting mid-flight detour updates cancel the camera move.
 */
@Composable
fun AlongRouteCameraEffects(
    alongState: AlongRouteState?,
    routePosition: () -> GeoPoint?,
    viewportSize: DpSize?,
    layoutDirection: LayoutDirection,
    currentZoom: () -> Double,
    recenterTick: Int,
    onFitBounds: suspend (AlongRouteFitTarget) -> Unit,
    onFocusPlace: suspend (AlongRouteFocusTarget) -> Unit,
    hasTopBanner: Boolean = true,
) {
    val searchShowingResults = alongState?.open == true && alongState.showingResults
    val shownUris =
        remember(alongState?.results) {
            alongState
                ?.results
                ?.mapNotNull { item ->
                    item.result.place.point
                        ?.let { item.result.place.uri }
                }?.toSet()
                .orEmpty()
        }
    val latestAlongState by rememberUpdatedState(alongState)
    val latestRoutePosition by rememberUpdatedState(routePosition)
    val latestCurrentZoom by rememberUpdatedState(currentZoom)
    var fittedAlongKey by remember { mutableStateOf<Any?>(null) }
    var handledRecenterTick by remember { mutableIntStateOf(0) }

    LaunchedEffect(
        searchShowingResults,
        alongState?.searchId,
        alongState?.loading,
        shownUris,
        alongState?.sortByCheapest,
        alongState?.activeFuelGrade,
        alongState?.selectedUri,
        viewportSize,
        layoutDirection,
        recenterTick,
    ) {
        if (!searchShowingResults) {
            fittedAlongKey = null
            handledRecenterTick = recenterTick
            return@LaunchedEffect
        }
        val state = latestAlongState ?: return@LaunchedEffect
        if (state.selectedUri != null) {
            fittedAlongKey = null
            return@LaunchedEffect
        }
        if (state.loading) return@LaunchedEffect
        if (state.results.isEmpty()) {
            fittedAlongKey = null
            return@LaunchedEffect
        }
        val fitKey =
            listOf(
                state.searchId,
                state.sortByCheapest,
                state.activeFuelGrade,
                shownUris,
                viewportSize,
                layoutDirection,
            )
        val forceRecenter = recenterTick != handledRecenterTick
        if (fittedAlongKey == fitKey && !forceRecenter) return@LaunchedEffect
        val resultPoints = state.results.mapNotNull { it.result.place.point }
        if (resultPoints.isEmpty()) {
            fittedAlongKey = null
            return@LaunchedEffect
        }
        // Near 20:00 the results are hours ahead: the map frames them alone, not the driver with them.
        val routePos = if (state.nearEvening) null else latestRoutePosition()
        val boxPoints = if (routePos != null) resultPoints + routePos else resultPoints
        val bounds = fitBoundingBox(boxPoints, marginDegrees = 0.002, minSpanDegrees = 0.01) ?: return@LaunchedEffect
        val fitPadding = alongRouteFitPadding(viewportSize, layoutDirection, hasTopBanner)
        onFitBounds(
            AlongRouteFitTarget(
                bounds = GeoBox(west = bounds.west, south = bounds.south, east = bounds.east, north = bounds.north),
                left = fitPadding.calculateLeftPadding(layoutDirection),
                top = fitPadding.calculateTopPadding(),
                right = fitPadding.calculateRightPadding(layoutDirection),
                bottom = fitPadding.calculateBottomPadding(),
            ),
        )
        fittedAlongKey = fitKey
        handledRecenterTick = recenterTick
    }

    LaunchedEffect(
        searchShowingResults,
        alongState?.selectedUri,
        viewportSize,
        layoutDirection,
        recenterTick,
    ) {
        if (!searchShowingResults) return@LaunchedEffect
        val point =
            latestAlongState
                ?.selectedPlace
                ?.result
                ?.place
                ?.point ?: return@LaunchedEffect
        val targetZoom = maxOf(latestCurrentZoom(), ALONG_ROUTE_SELECT_MIN_ZOOM)
        val focusPadding = alongRouteFocusPadding(viewportSize, layoutDirection, hasTopBanner)
        onFocusPlace(
            AlongRouteFocusTarget(
                center = point,
                zoom = targetZoom,
                left = focusPadding.calculateLeftPadding(layoutDirection),
                top = focusPadding.calculateTopPadding(),
                right = focusPadding.calculateRightPadding(layoutDirection),
                bottom = focusPadding.calculateBottomPadding(),
            ),
        )
    }
}

/** Builds [GuidanceSearchUi] for searching along the remaining route and tracks time-zone loading. */
@Composable
fun rememberAlongRouteSearchUi(
    alongController: AlongRouteController,
    alongState: AlongRouteState,
    directions: DirectionsController,
    voiceInput: VoiceQueryInput?,
    now: Instant,
    zonesVersion: StateFlow<Int> = PlaceTimeZones.version,
    hasTileSheet: Boolean = true,
): GuidanceSearchUi {
    val tzVersion by zonesVersion.collectAsStateWithLifecycle()
    val onClose = remember(alongController) { alongController::close }
    val onBackToTiles =
        remember(alongController, hasTileSheet) { if (hasTileSheet) alongController::backToTiles else alongController::close }
    val onPickTile =
        remember(alongController, directions) {
            { tile: to.pubky.maps.search.AlongRouteTile ->
                directions.directions.value?.let { alongController.pickTile(tile, it) }
                    ?: Unit
            }
        }
    val onSubmitQuery =
        remember(alongController, directions) {
            { query: String ->
                directions.directions.value?.let { alongController.searchText(query, it) }
                    ?: Unit
            }
        }
    val onPickPlace =
        remember(alongController, directions, alongState.nearEvening, alongState.searchedRoute) {
            { picked: to.pubky.maps.search.AlongRoutePlace ->
                val liveState = alongController.state.value
                if (liveState.open) {
                    val p = picked.result.place
                    val pt = p.point
                    if (pt != null) {
                        val nearEvening = alongState.nearEvening || liveState.nearEvening
                        val searchedRoute = alongState.searchedRoute ?: liveState.searchedRoute
                        val stop = RouteStop(p.uri, pt, alongRoutePlaceTitle(picked.result), p.osm)
                        if (directions.directions.value?.guiding == true) {
                            directions.addNextStop(
                                stop,
                                insertAfterEarlierStops = nearEvening,
                                routeAlongMeters = picked.routeAlongMeters,
                                searchedRoute = searchedRoute,
                            )
                        } else {
                            directions.addStop(
                                stop,
                                insertAfterEarlierStops = true,
                                routeAlongMeters = picked.routeAlongMeters,
                                searchedRoute = searchedRoute,
                            )
                        }
                    }
                    alongController.close()
                }
            }
        }
    val onSelectPlace = remember(alongController) { { uri: String? -> alongController.selectPlace(uri) } }
    val onVoiceSearch =
        remember(voiceInput, alongController, directions) {
            voiceInput?.let { input ->
                {
                    input.launch { spoken ->
                        directions.directions.value?.let { alongController.searchText(spoken, it) }
                    }
                }
            }
        }
    val onToggleCheapestFuel = remember(alongController) { alongController::toggleCheapestFuel }
    val onFuelGradeChange = remember(alongController) { { grade: to.pubky.maps.fuel.FuelGrade -> alongController.setFuelGrade(grade) } }
    val onToggleOvernightFilter = remember(alongController) { alongController::toggleOvernightFilter }
    val onToggleNearEvening =
        remember(alongController, directions) {
            { directions.directions.value?.let { alongController.toggleNearEvening(it) } ?: Unit }
        }
    return GuidanceSearchUi(
        state = alongState,
        onClose = onClose,
        onBackToTiles = onBackToTiles,
        onPickTile = onPickTile,
        onSubmitQuery = onSubmitQuery,
        onPickPlace = onPickPlace,
        onSelectPlace = onSelectPlace,
        onVoiceSearch = onVoiceSearch,
        onToggleCheapestFuel = onToggleCheapestFuel,
        onFuelGradeChange = onFuelGradeChange,
        onToggleOvernightFilter = onToggleOvernightFilter,
        onToggleNearEvening = onToggleNearEvening,
        now = PlaceClock(now, TimeZone.currentSystemDefault(), tzVersion),
        hasTileSheet = hasTileSheet,
    )
}

/**
 * Coordinates [GuidanceFollow] with along-route search results: keeps [GuidanceFollow] as the sole
 * owner of `following` and map gestures, marks it busy while along-route search or a tapped-place
 * card is open so the 10-second return rule stays paused, suppresses driver tracking ([followsNow])
 * while results show, re-centres on results close or camera framing, and increments
 * [recenterAlongTick] when **Re-centre** is tapped over shown results.
 */
@Stable
class GuidanceFollowingState(
    val following: Boolean,
    val followsNow: Boolean,
    val recenterAlongTick: Int,
    val onRecenter: () -> Unit,
    val onResultsCameraMove: () -> Unit,
)

/** Builds and updates [GuidanceFollowingState] for live guidance and Compose tests. */
@Composable
fun rememberGuidanceFollowingState(
    guiding: Boolean,
    alongState: AlongRouteState?,
    hasTappedPlace: Boolean,
    positions: Flow<GeoPoint>,
    cameraKey: Any?,
    readCamera: () -> GuidedCamera,
): GuidanceFollowingState {
    val follow =
        rememberGuidanceFollow(
            guiding = guiding,
            cameraKey = cameraKey,
            readCamera = readCamera,
            positions = positions,
            busy = alongState?.open == true || hasTappedPlace,
        )
    val searchShowingResults = alongState?.open == true && alongState.showingResults
    val searchHasPins = searchShowingResults && alongState.results.any { it.result.place.point != null }
    val searchHoldsCamera = searchShowingResults && (alongState.loading || searchHasPins)
    val currentSearchHasPins by rememberUpdatedState(searchHasPins)
    var wasHoldingCamera by remember { mutableStateOf(false) }
    var recenterAlongTick by remember { mutableIntStateOf(0) }
    LaunchedEffect(searchHoldsCamera, guiding) {
        if (wasHoldingCamera && !searchHoldsCamera && guiding) {
            follow.recentre()
        }
        wasHoldingCamera = searchHoldsCamera
    }
    return GuidanceFollowingState(
        following = follow.following,
        followsNow = guiding && follow.following && !follow.held && !searchHoldsCamera,
        recenterAlongTick = recenterAlongTick,
        onRecenter = {
            follow.recentre()
            if (currentSearchHasPins) recenterAlongTick += 1
        },
        onResultsCameraMove = { if (!follow.following) follow.recentre() },
    )
}

internal suspend fun pollTransitTicks(
    started: Flow<Boolean>,
    intervalMs: Long = ARRIVAL_TICK_MS,
    now: () -> Instant = { Clock.System.now() },
    onTick: (Instant) -> Unit,
) {
    var wasStopped = false
    started.distinctUntilChanged().collectLatest { onScreen ->
        if (!onScreen) {
            wasStopped = true
            return@collectLatest
        }
        if (wasStopped) {
            wasStopped = false
            onTick(now())
        }
        while (true) {
            delay(intervalMs)
            onTick(now())
        }
    }
}

/**
 * Speaks turn-by-turn prompts through the on-screen [speaker] when [useInUiSpeaker] is true,
 * restarting collection once [speaker] becomes ready so the first prompt is not missed while
 * waiting for speech initialization.
 */
@Composable
fun GuidanceSpeechEffect(
    directions: DirectionsController,
    useInUiSpeaker: Boolean,
    speaker: Speaker?,
    voice: Boolean,
    distanceUnit: DistanceUnit,
) {
    val currentSpeaker by rememberUpdatedState(speaker)
    val currentVoice by rememberUpdatedState(voice)
    val currentUnit by rememberUpdatedState(distanceUnit)
    LaunchedEffect(directions, useInUiSpeaker, speaker != null) {
        if (!useInUiSpeaker || speaker == null) return@LaunchedEffect
        speakGuidance(directions.directions, directions.voicePrompts, { currentSpeaker }, { currentVoice }, { currentUnit })
    }
    LaunchedEffect(speaker, voice) { if (!voice) speaker?.stop() }
}

/**
 * Keeps [locationState] recovering from [LocationTrackingStatus.Unavailable] during guidance, stops
 * foreground estimation on location loss when [GuidanceService] is not active, and feeds real
 * fixes plus 1 Hz ticks to [directions] when on-screen guidance owns location.
 */
@Composable
fun GuidanceLocationCollectionEffect(
    directions: DirectionsController,
    locationState: LocationState,
    guiding: Boolean,
    isTransit: Boolean,
    arrived: Boolean,
    bgLocationActive: Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val retryActive = guiding && !arrived && !bgLocationActive && locationState.permission !is LocationPermission.NotGranted
    LaunchedEffect(locationState, retryActive, lifecycle) {
        if (!retryActive) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var wait = 1.seconds
            snapshotFlow { locationState.status }
                .collectLatest { status ->
                    if (status is LocationTrackingStatus.Unavailable) {
                        while (true) {
                            delay(wait)
                            // Unavailable stays until retried, also once location services are switched back on.
                            if (locationState.status is LocationTrackingStatus.Unavailable) {
                                wait = minOf(wait * 2, 10.seconds)
                                locationState.retry()
                            }
                        }
                    } else if (status is LocationTrackingStatus.Tracking) {
                        wait = 1.seconds
                    }
                }
        }
    }
    val locationAvailable =
        locationState.permission !is LocationPermission.NotGranted &&
            locationState.status !is LocationTrackingStatus.Unavailable
    LaunchedEffect(directions, guiding, isTransit, bgLocationActive, locationAvailable) {
        if (guiding && !isTransit && !bgLocationActive && !locationAvailable) {
            directions.stopEstimation()
        }
    }
    LaunchedEffect(directions, guiding, bgLocationActive, locationAvailable) {
        if (!guiding || bgLocationActive || !locationAvailable) return@LaunchedEffect
        snapshotFlow { locationState.lastLocation?.let { it to locationState.lastLocationMeasurementMark } }
            .mapNotNull { pair -> pair?.let { (loc, mark) -> loc.point?.let { Triple(it, loc, mark) } } }
            .collect { (pt, loc, mark) ->
                val age = mark?.elapsedNow()?.coerceAtLeast(Duration.ZERO) ?: Duration.ZERO
                directions.guide(pt, loc.accuracyMeters, loc.measuredAt, age = age)
            }
    }
    GuidanceEstimationTickEffect(directions, active = guiding && !isTransit && !arrived && !bgLocationActive && locationAvailable)
}

/** Ticks tunnel/gap dead-reckoning once a second while guiding on screen without [GuidanceService]. */
@Composable
internal fun GuidanceEstimationTickEffect(
    directions: DirectionsController,
    active: Boolean,
) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(directions, active, lifecycle) {
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            while (true) {
                delay(1.seconds)
                directions.tickGuidance()
            }
        }
    }
}

/**
 * Emits turn and arrival vibrations for [directions] while composed; kept in [GuidanceRoute] only
 * so [LockedGuidancePage] never duplicates vibrations when both activities are alive.
 */
@Composable
fun GuidanceVibrationEffect(directions: DirectionsController) {
    val vibrator = rememberGuidanceVibrator()
    val currentVibrator by rememberUpdatedState(vibrator)
    LaunchedEffect(directions) { vibrateGuidance(directions.directions, directions.guidanceCues) { currentVibrator } }
}
