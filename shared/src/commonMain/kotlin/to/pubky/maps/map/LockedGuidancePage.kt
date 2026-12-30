package to.pubky.maps.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapNotNull
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.location.rememberDefaultLocationProvider
import org.maplibre.compose.location.rememberLocationState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerLists
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.net.rememberConnected
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.regions.regionsStyle
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.GuidanceBackground
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.TransitStepKind
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.hasArrived
import to.pubky.maps.routing.resolvedPlaceName
import to.pubky.maps.routing.transitGuidanceArrivalText
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.isAppDark
import kotlin.time.Instant

private const val LOCKED_TRANSIT_WALK_ZOOM = 16.0
private const val LOCKED_TRANSIT_RIDE_ZOOM = 14.5
private const val LOCKED_TRANSIT_FOLLOW_PADDING = 0.14f
private const val LOCKED_GUIDANCE_ROOM_AHEAD = 0.4f

/**
 * Dedicated lock-screen guidance page rendered inside `LockedGuidanceActivity`. Shows only the live
 * map, route line, next turn banner, remaining time/distance/arrival, End, voice toggle, Re-centre,
 * passive map attribution, and passive GPS/tunnel notices — with no navigation host, place pages,
 * search, stops editing, dialogs, links, account UI, or `KeepScreenOn`.
 */
@Composable
fun LockedGuidancePage(
    directions: DirectionsController,
    servers: ServerLists,
    offlineMode: Boolean,
    hasRegions: Boolean,
    customAreas: List<AreaBounds>,
    voiceGuidance: Boolean,
    onVoiceGuidanceChange: (Boolean) -> Unit,
    onRequestUnlock: () -> Unit = {},
    guidanceBackground: GuidanceBackground? = null,
) {
    LockedGuidancePageHost(
        directions = directions,
        servers = servers,
        offlineMode = offlineMode,
        hasRegions = hasRegions,
        customAreas = customAreas,
        voiceGuidance = voiceGuidance,
        onVoiceGuidanceChange = onVoiceGuidanceChange,
        onRequestUnlock = onRequestUnlock,
        guidanceBackground = guidanceBackground,
    )
}

/** Host for [LockedGuidancePage] that keeps the live map layer swappable in tests. */
@Composable
fun LockedGuidancePageHost(
    directions: DirectionsController,
    servers: ServerLists,
    offlineMode: Boolean,
    hasRegions: Boolean,
    customAreas: List<AreaBounds>,
    voiceGuidance: Boolean,
    onVoiceGuidanceChange: (Boolean) -> Unit,
    onRequestUnlock: () -> Unit = {},
    guidanceBackground: GuidanceBackground? = null,
    mapLayer: @Composable (
        open: Directions,
        estimatedLocation: EstimatedLocation?,
        styleRetry: MapStyleRetry,
        dark: Boolean,
        content: @Composable (
            following: Boolean,
            onRecenter: () -> Unit,
            lastKnownPoint: () -> GeoPoint?,
            mapContent: @Composable () -> Unit,
        ) -> Unit,
    ) -> Unit = { open, estimatedLocation, styleRetry, dark, content ->
        LockedGuidanceLiveMap(
            directions = directions,
            open = open,
            estimatedLocation = estimatedLocation,
            styleRetry = styleRetry,
            dark = dark,
            content = content,
        )
    },
) {
    val open = directions.directions.collectAsState().value
    if (open == null || !open.guiding || open.hasArrived) {
        return
    }
    val dark = isAppDark
    val connected = rememberConnected()
    val position = open.position ?: open.place
    val rest = MapRestView(position.lon, position.lat, GUIDANCE_ZOOM)
    val areaInView = customAreaInView(rest, customAreas, hasRegions)
    val sources =
        mapStyleList(
            online = mapStylesShown(servers),
            regions = regionsStyle(dark),
            offlineMode = offlineMode,
            hasRegions = hasRegions,
            connected = connected,
            areaInView = areaInView,
        )
    val styleRetry = rememberMapStyleRetry(sources, connected)
    val attribution = mapCreditsOf(style = (styleRetry.fallback.current ?: sources.first()).attribution, layers = emptyList())
    val estimatedLocation = estimatedLocationOf(open)
    mapLayer(open, estimatedLocation, styleRetry, dark) { following, onRecenter, lastKnownPoint, mapContent ->
        LockedGuidanceOverlayHost(
            directions = directions,
            open = open,
            attribution = attribution,
            offlineMode = offlineMode,
            voiceGuidance = voiceGuidance,
            onVoiceGuidanceChange = onVoiceGuidanceChange,
            onRequestUnlock = onRequestUnlock,
            guidanceBackground = guidanceBackground,
            following = following,
            onRecenter = onRecenter,
            lastKnownPoint = lastKnownPoint,
            mapContent = mapContent,
        )
    }
}

@Composable
private fun LockedGuidanceLiveMap(
    directions: DirectionsController,
    open: Directions,
    estimatedLocation: EstimatedLocation?,
    styleRetry: MapStyleRetry,
    dark: Boolean,
    content: @Composable (
        following: Boolean,
        onRecenter: () -> Unit,
        lastKnownPoint: () -> GeoPoint?,
        mapContent: @Composable () -> Unit,
    ) -> Unit,
) {
    val position = open.position ?: open.place
    val locationState = rememberLocationState(provider = rememberDefaultLocationProvider())
    val routeDisplay = rememberRouteLineDisplay(open)
    var drawnRoute by remember { mutableStateOf<String?>(routeDisplay?.key) }
    val initialCamera =
        remember {
            val isTransit = open.mode == TravelMode.Transit
            val zoom =
                when {
                    !isTransit -> GUIDANCE_ZOOM
                    open.transitProgress?.kind == TransitStepKind.Walk -> LOCKED_TRANSIT_WALK_ZOOM
                    else -> LOCKED_TRANSIT_RIDE_ZOOM
                }
            val bearing = if (isTransit) 0.0 else (open.progress?.ahead ?: 0.0)
            CameraPosition(center = Position(longitude = position.lon, latitude = position.lat), zoom = zoom, bearing = bearing)
        }
    val mapState =
        rememberMapState(
            baseStyle = styleRetry.current?.let { BaseStyle.Uri(it.url) } ?: BaseStyle.Empty,
            initialCameraPosition = initialCamera,
        ) {
            routeDisplay?.let { display ->
                RouteLine(
                    points = display.points,
                    route = display.key,
                    drawn = routeLineDrawn(drawnRoute, display.key),
                    onDrawn = { drawnRoute = display.key },
                )
            }
            open.shownTransitLine?.let { itinerary ->
                TransitRouteLine(itinerary = itinerary, dark = dark, focusedStop = open.focusedTransitStop)
            }
            UserLocationIndicator(locationState, estimatedLocation)
        }
    LaunchedEffect(mapState, styleRetry) {
        snapshotFlow { mapState.style.loadState to mapState.style.baseStyle }
            .collect { (loadState, style) ->
                if (style is BaseStyle.Uri) {
                    when (loadState) {
                        is StyleLoadState.Failed -> styleRetry.onStyleFailed(style.uri)
                        is StyleLoadState.Ready -> styleRetry.onStyleReady()
                        else -> Unit
                    }
                }
            }
    }

    val positions = remember(directions) { lockedGuidanceFollowPositions(directions) }
    val follow =
        rememberGuidanceFollow(
            guiding = true,
            cameraKey = mapState,
            readCamera = {
                GuidedCamera(
                    mapState.cameraPosition,
                    mapState.cameraMoveReason == CameraMoveReason.Gesture,
                    mapState.isCameraMoving,
                )
            },
            positions = positions,
            busy = false,
        )
    LaunchedEffect(directions, follow.following && !follow.held) {
        if (!follow.following || follow.held) return@LaunchedEffect
        directions.directions
            .map { d ->
                d?.position?.let { pos ->
                    val transit = d.mode == TravelMode.Transit
                    val zoom =
                        if (!transit) {
                            GUIDANCE_ZOOM
                        } else if (d.transitProgress?.kind == TransitStepKind.Walk) {
                            LOCKED_TRANSIT_WALK_ZOOM
                        } else {
                            LOCKED_TRANSIT_RIDE_ZOOM
                        }
                    val bearing = if (transit) 0.0 else (d.progress?.ahead ?: mapState.cameraPosition.bearing)
                    Triple(pos, zoom, bearing to transit)
                }
            }.filterNotNull()
            .distinctUntilChanged()
            .collectLatest { (at, zoom, bearingAndTransit) ->
                val (bearing, transit) = bearingAndTransit
                val height = mapState.viewport?.size?.height
                val padding =
                    if (transit) {
                        height?.let { DpPadding(top = it * LOCKED_TRANSIT_FOLLOW_PADDING, bottom = it * LOCKED_TRANSIT_FOLLOW_PADDING) }
                            ?: mapState.cameraPosition.padding
                    } else {
                        DpPadding(
                            top = height?.times(LOCKED_GUIDANCE_ROOM_AHEAD) ?: mapState.cameraPosition.padding.calculateTopPadding(),
                        )
                    }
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
    content(
        follow.following,
        { follow.recentre() },
        { locationState.lastLocation?.position?.toGeoPointOrNull() },
    ) {
        MaplibreMap(
            state = mapState,
            interactions = MapInteractions {},
        ) {}
    }
}

/**
 * Lock-screen guidance host above the map slot: never speaks, never collects positions, and
 * never vibrates on its own (`GuidanceService` owns speech and location, `GuidanceRoute` owns
 * vibration).
 */
@Composable
fun LockedGuidanceOverlayHost(
    directions: DirectionsController,
    open: Directions,
    attribution: List<AttributionLink>,
    offlineMode: Boolean,
    voiceGuidance: Boolean,
    onVoiceGuidanceChange: (Boolean) -> Unit,
    onRequestUnlock: () -> Unit,
    guidanceBackground: GuidanceBackground?,
    following: Boolean,
    onRecenter: () -> Unit,
    lastKnownPoint: () -> GeoPoint?,
    readPositionTrouble: @Composable (Directions) -> PositionTrouble? = { current ->
        rememberGuidancePositionTrouble(current)
    },
    mapContent: @Composable () -> Unit,
) {
    val isTransit = open.mode == TravelMode.Transit
    val bgSpeechOwned = guidanceBackground?.speechOwned?.collectAsStateWithLifecycle()?.value ?: false
    val bgSpeakerAvailable = guidanceBackground?.speakerAvailable?.collectAsStateWithLifecycle()?.value
    val voiceAvailable = bgSpeechOwned && bgSpeakerAvailable == true
    rememberTransitLivePoll(directions, isTransit && !offlineMode)

    val now = rememberTransitArrivalNow(directions, guiding = true)
    val trouble = readPositionTrouble(open)
    val arrival =
        if (open.status is RouteStatus.TransitFound) {
            transitGuidanceArrivalText(open)
        } else {
            rememberGuidanceArrival(open, now)
        }
    val notice = guidanceNotice(offlineMode, emptySet(), emptySet(), trouble, troubleFixable = false)
    val ui =
        buildLockedGuidanceUi(
            open = open,
            arrival = arrival,
            following = following,
            onRecenter = onRecenter,
            onRouteAgain = {
                if (isTransit) {
                    directions.replanTransit()
                } else {
                    guidanceRouteAgainPosition(open, lastKnownPoint())?.let(directions::routeAgainFrom)
                }
            },
            onEnd = directions::endGuidance,
            voice = voiceGuidance.takeIf { voiceAvailable },
            onVoiceChange = onVoiceGuidanceChange,
            now = now,
            positionTrouble = trouble,
        )
    LockedGuidanceContent(
        guidance = ui,
        attribution = attribution,
        notice = notice,
        onRequestUnlock = onRequestUnlock,
        mapContent = mapContent,
    )
}

/** Live user positions emitted by [directions] for auto-recentring on [LockedGuidancePage]. */
internal fun lockedGuidanceFollowPositions(directions: DirectionsController): Flow<GeoPoint> =
    directions.directions.mapNotNull { it?.position }

/** Builds a [GuidanceUi] stripped of all non-guidance and other-page actions for the lock screen. */
fun buildLockedGuidanceUi(
    open: Directions,
    arrival: String?,
    following: Boolean,
    onRecenter: () -> Unit,
    onRouteAgain: () -> Unit,
    onEnd: () -> Unit,
    voice: Boolean?,
    onVoiceChange: (Boolean) -> Unit,
    now: Instant?,
    positionTrouble: PositionTrouble?,
): GuidanceUi =
    GuidanceUi(
        directions = open,
        placeName = open.resolvedPlaceName(),
        arrival = arrival,
        following = following,
        onRecenter = onRecenter,
        onRouteAgain = onRouteAgain,
        onEnd = onEnd,
        voice = voice,
        onVoiceChange = onVoiceChange,
        now = now,
        positionTrouble = positionTrouble,
        onFixPosition = null,
    )

/**
 * Plain-state locked guidance layout: renders [mapContent] behind [GuidanceOverlay] with stops,
 * snackbars, along-route search, place cards, and clickable attribution/notice navigation disabled.
 */
@Composable
fun LockedGuidanceContent(
    guidance: GuidanceUi,
    attribution: List<AttributionLink>,
    notice: MapNotice? = null,
    onRequestUnlock: () -> Unit = {},
    mapContent: @Composable () -> Unit,
) {
    SystemBack(enabled = true) { onRequestUnlock() }
    val snackbarHostState = remember { SnackbarHostState() }
    Box(Modifier.fillMaxSize()) {
        mapContent()
        GuidanceOverlay(
            guidance = guidance,
            attribution = attribution,
            snackbarHostState = snackbarHostState,
            onOpenMapData = {},
            snackbars = false,
            showStops = false,
            creditsEnabled = false,
        ) {
            NoticePlace(notice, NoticeActions(), gapAbove = Space.sm)
        }
    }
}
