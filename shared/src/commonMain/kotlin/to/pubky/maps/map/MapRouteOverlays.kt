package to.pubky.maps.map

import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableIntState
import androidx.compose.runtime.MutableLongState
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapNotNull
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.yield
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.location.LocationState
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.compose.style.BaseStyle
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Position
import to.pubky.maps.account.AccountUser
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.LAYER_ZOOM_TARGET_EPS
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapTheme
import to.pubky.maps.config.NO_SHARPER_IMAGERY_TEXT
import to.pubky.maps.config.SatelliteLayerWindow
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.ServerLists
import to.pubky.maps.config.Service
import to.pubky.maps.config.reaches
import to.pubky.maps.fuel.FuelGrade
import to.pubky.maps.fuel.fuelStationUri
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.OfflineMaps
import to.pubky.maps.offline.regions.RegionMapFiles
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.place.BitcoinLayerState
import to.pubky.maps.place.DepartureRunRestore
import to.pubky.maps.place.DepartureRunState
import to.pubky.maps.place.ForagingFindCell
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.MapPlace
import to.pubky.maps.place.OpenInApps
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceRefSaver
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.StreetPhotoLayerState
import to.pubky.maps.place.StreetViewStart
import to.pubky.maps.place.foragingCellOf
import to.pubky.maps.place.summarizeForests
import to.pubky.maps.place.title
import to.pubky.maps.routes.showSavedRouteMessage
import to.pubky.maps.routing.AlternativeRouteOption
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.GuidanceBackground
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.LastRouteStore
import to.pubky.maps.routing.MapEmissionZoneDetail
import to.pubky.maps.routing.RouteCamera
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TransitItinerary
import to.pubky.maps.routing.TransitStopPoint
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.VoiceQueryInput
import to.pubky.maps.routing.throughPointsForNewPlace
import to.pubky.maps.routing.throughPointsForNewStart
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchServices
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.categoryOnMap
import to.pubky.maps.search.osmIdFromUrl
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.Track
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.isAppDark
import to.pubky.maps.ui.reducedMotion
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.SavedEntry
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteMessages
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * Runs map-level side effects that observe [mapState] and [styleRetry] (compass turn, Pubky/POI
 * style watchers, satellite overlay, style failover, first-drawn, render stats, resting views, and
 * link/track/write messages).
 */
@Composable
internal fun MapRouteMapEffects(
    mapState: MapState,
    chrome: MapChromeState,
    poiTiles: PoiTiles,
    pubkyPlaces: List<MapPlace>,
    places: PlaceServices?,
    satelliteActive: Boolean,
    hideBaseTransitSymbols: Boolean = false,
    styleRetry: MapStyleRetry,
    onMapDrawn: () -> Unit,
    onMapRenderStats: ((MapRenderStats) -> Unit)?,
    onViewRested: (MapView) -> Unit,
    links: MapLinkConfig,
    tracks: MapTrackConfig,
    writeController: WriteController?,
    snackbarHostState: SnackbarHostState,
) {
    LaunchedEffect(mapState) {
        snapshotFlow { mapState.cameraPosition.let { it.bearing != 0.0 || it.pitch != 0.0 } }.collect { chrome.turned = it }
    }

    TrackPubkyPois(poiTiles, mapState, pubkyPlaces, places?.styleIcons)
    DensePois(mapState, hideTransit = hideBaseTransitSymbols)
    SatelliteOverlay(mapState, active = satelliteActive)

    // A style that fails to load hands over to the next one in the list, and an automatic retry
    // runs once every style failed while the map is on screen and connected (rememberMapStyleRetry).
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

    // The first whole view of the map, for the start time (once per map: Android takes the first
    // report of an activity and ignores the later ones, e.g. back from Settings). A start that leaves
    // the map before it drew (a link to another page) reports when the user first comes back to it,
    // so such a start counts more than its map.
    val mapDrawn by rememberUpdatedState(onMapDrawn)
    LaunchedEffect(mapState) {
        val styleReady =
            snapshotFlow { mapState.style.loadState is StyleLoadState.Ready && mapState.style.baseStyle is BaseStyle.Uri }
        if (awaitMapDrawn(mapState.events, styleReady)) mapDrawn()
    }

    val mapRenderStatsCallback by rememberUpdatedState(onMapRenderStats)
    LaunchedEffect(mapState, mapRenderStatsCallback != null) {
        val callback = mapRenderStatsCallback ?: return@LaunchedEffect
        var rasterLayers = runCatching { mapState.style.layers.count { it.type == "raster" } }.getOrDefault(0)
        launch {
            snapshotFlow {
                runCatching { mapState.style.layers.count { it.type == "raster" } }.getOrDefault(rasterLayers)
            }.collect { count ->
                rasterLayers = count
                callback(MapRenderStats(rasterLayers = count))
            }
        }
        mapState.events.collect { event ->
            val stats = (event as? MapEvent.FrameRendered)?.stats ?: return@collect
            callback(
                MapRenderStats(
                    encodingMicros = stats.encodingTime.inWholeMicroseconds,
                    renderingMicros = stats.renderingTime.inWholeMicroseconds,
                    drawCalls = stats.drawCallCount,
                    totalDrawCalls = stats.totalDrawCallCount,
                    rasterLayers = rasterLayers,
                ),
            )
        }
    }

    // The next start opens where the camera last rested, or where the user had moved it when the map
    // left the screen.
    val viewRested by rememberUpdatedState(onViewRested)
    LaunchedEffect(mapState) {
        val cameras =
            snapshotFlow {
                CameraReport(mapState.cameraPosition, mapState.isCameraMoving, mapState.cameraMoveReason == CameraMoveReason.Gesture)
            }
        saveRestingViews(cameras) { viewRested(it) }
    }

    LaunchedEffect(links.messages) { links.messages.collect { snackbarHostState.showOnly(it) } }
    LaunchedEffect(tracks.messages) { tracks.messages.collect { snackbarHostState.showOnly(it) } }
    LaunchedEffect(tracks.savedMessages) {
        tracks.savedMessages.collectLatest { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            snackbarHostState.showSavedRouteMessage(message)
        }
    }
    // A write that could not be made, or that waits for a connection, says so.
    writeController?.let { WriteMessages(it, snackbarHostState) }
}

@Stable
internal class MapStyleRouteState(
    val shownTrack: Track?,
    val openTrack: OpenTrack?,
    val trackMark: TrackMarkAt?,
    val routePoints: List<GeoPoint>?,
    val drawnRoute: String?,
    val onDrawnRouteChange: (String?) -> Unit,
    val routeKey: String?,
    val alternativeRoutes: List<AlternativeRouteOption> = emptyList(),
    val onSelectAlternative: ((Int) -> Unit)? = null,
    val selectedTransit: TransitItinerary?,
    val focusedTransitStop: GeoPoint?,
    val departureRun: DepartureRunState? = null,
    val onSelectDepartureStop: ((TransitStopPoint) -> Unit)? = null,
    val routeStart: GeoPoint?,
    val visibleStops: Pair<List<RouteStop>, Int>,
    val throughPoints: List<GeoPoint> = emptyList(),
    val cameras: List<RouteCamera> = emptyList(),
    val markedStep: GeoPoint?,
    val estimatedLocation: EstimatedLocation? = null,
    val transitVectorActive: Boolean = false,
    val transitOverpassCollections: TransitOverpassCollections? = null,
    val transitReloadToken: Int = 0,
    val tappedTransitRoute: TappedTransitRoute? = null,
    val tappedTransitRouteDetails: TransitVectorRouteDetails? = null,
    val focusedTransitVectorStop: GeoPoint? = null,
    val onSelectTransitStop: ((TransitVectorStop) -> Unit)? = null,
)

@Stable
internal class MapStylePinState(
    val pubkyPlaces: List<MapPlace>,
    val shownDetails: List<MapDetail>,
    val savedPins: List<SavedEntry>,
    val collectionData: ShownPlaceList?,
    val onCollectionPinSelect: (CollectionMapPlace) -> Unit,
    val pinnedPoint: GeoPoint?,
    val grownPin: String?,
    val onGrownPinChange: (String?) -> Unit,
    val search: SearchServices?,
    val searchPins: SearchState?,
    val pinsUnderPage: Boolean,
    val onClusterTarget: (ClusterTap) -> Unit,
    val alongRoutePins: State<AlongRoutePinsState?> = mutableStateOf(null),
    val mapFuelPins: State<MapFuelOverlayState> = EmptyMapFuelOverlayState,
)

@Stable
internal class MapStyleLayersInput(
    val servers: ServerLists,
    val dark: Boolean,
    val detailLayers: MapDetailLayers,
    val satelliteWindow: MutableState<SatelliteLayerWindow?>,
    val poiTiles: PoiTiles,
    val guiding: Boolean,
    val transitGuiding: Boolean,
    /** An area or the spot of Add a spot is picked: taps on pins open nothing. */
    val mapTapsBlocked: Boolean,
    /** The pin of Add a spot is placed: no result is drawn as the focused one, whose pin would look like it. */
    val pickingSpot: Boolean = false,
    val alongRouteOpen: Boolean = false,
    val locationState: LocationState,
    val foraging: ForagingMapState,
    val emissionZoneMapData: EmissionZoneMapData = EmptyEmissionZoneMapData,
    val places: PlaceServices?,
    val writes: MapWriteConfig,
    val scope: CoroutineScope,
    val currentLinkedPlace: () -> LinkedPlaceState,
    val savedPinJob: MutableState<Job?>,
    val openTapped: (PlaceRef) -> Unit,
    val routes: MapStyleRouteState,
    val pins: MapStylePinState,
)

/**
 * Whether a tap on a foraging cell, forest or find opens its panel: not while the along-route search is open,
 * nor while an area or the spot of Add a spot is picked (the panel would cover the pin and its button).
 */
internal fun foragingPinOpens(
    alongRouteOpen: Boolean,
    mapTapsBlocked: Boolean,
): Boolean = !alongRouteOpen && !mapTapsBlocked

/**
 * Draws the map type, overlay layers, tracks, routes, POIs, bookmarks and search pins into
 * `rememberMapState`.
 */
@Composable
internal fun MapStyleLayers(input: MapStyleLayersInput) {
    val noMotion = reducedMotion()
    val detailLayers = input.detailLayers
    val poiTiles = input.poiTiles
    val poiBase = poiTiles.base
    val openTapped = input.openTapped
    // The map type over the base map's roads and areas, the overlays over it, all under its labels.
    detailLayers.typeTiles.value?.let { (type, server) ->
        val window = input.satelliteWindow.value
        MapTypeTiles(
            type,
            server,
            overlayAnchor = poiBase?.overlayAnchor,
            satelliteAnchor = poiBase?.satelliteAnchor,
            satelliteServers = input.servers[Service.Satellite],
            satelliteViewBoxes = window?.boxes,
            satelliteIncludeRegional = window?.includeRegional ?: false,
            reducedMotion = noMotion,
        )
    }
    if (input.emissionZoneMapData.features.features
            .isNotEmpty()
    ) {
        EmissionZoneMapLayers(
            mapData = input.emissionZoneMapData,
            under = poiBase?.overlayAnchor,
        )
    }
    for ((detail, server) in detailLayers.overlayTiles.value) {
        DetailTiles(detail, server, overlayAnchor = poiBase?.overlayAnchor, reducedMotion = noMotion)
    }
    val routes = input.routes
    val transitStopHandler: (TransitVectorStop) -> Boolean = { stop ->
        val handler = routes.onSelectTransitStop
        if (mapTapBlocked(input.transitGuiding, input.mapTapsBlocked) || handler == null) {
            false
        } else {
            handler(stop)
            true
        }
    }
    if (routes.transitVectorActive) {
        TransitVectorMapLayers(
            transitReloadToken = routes.transitReloadToken,
            overlayAnchor = poiBase?.overlayAnchor,
            stopsAnchor = poiBase?.streetNames,
            font = poiBase?.font,
            dark = input.dark,
            satellite = detailLayers.satelliteActive,
            selectedRoute = routes.tappedTransitRoute,
            routeDetails = routes.tappedTransitRouteDetails,
            focusedStop = routes.focusedTransitVectorStop,
            onSelectStop = transitStopHandler,
        )
    } else if (routes.transitOverpassCollections != null) {
        TransitOverpassMapLayers(
            collections = routes.transitOverpassCollections,
            overlayAnchor = poiBase?.overlayAnchor,
            stopsAnchor = poiBase?.streetNames,
            font = poiBase?.font,
            dark = input.dark,
            satellite = detailLayers.satelliteActive,
            selectedRoute = routes.tappedTransitRoute,
            routeDetails = routes.tappedTransitRouteDetails,
            focusedStop = routes.focusedTransitVectorStop,
            onSelectStop = transitStopHandler,
        )
    }
    // Over the base map's fills, roads, and bridges; under its labels after them, the route, and every pin.
    detailLayers.photoTiles.value?.let { StreetPhotoCoverage(it, overlayAnchor = poiBase?.overlayAnchor) }
    detailLayers.trailWays.value?.let { shown ->
        TrailLines(
            shown,
            under = poiBase?.overlayAnchor,
            onSelect = { trail, at -> openTapped(trail.toPlaceRef(at)) },
        )
    }
    val pins = input.pins
    // Under a route, the location dot and every pin.
    routes.shownTrack?.let { TrackLine(it) }
    // On the track's line, under a route and every pin.
    val markPoint = remember(routes.openTrack, routes.trackMark) { trackMarkPoint(routes.openTrack, routes.trackMark) }
    markPoint?.let { TrackProfileMark(it) }
    val pubkyPois = remember(pins.pubkyPlaces, poiBase, poiTiles.found) { poiTiles.split(pins.pubkyPlaces) }
    val search = pins.search
    val searchPins = pins.searchPins
    val overnightPinsActive = searchPins?.overnightView == true && searchPins.mode == SearchMode.Results
    val pinnedResults =
        if (searchPins != null && search != null) {
            remember(searchPins.results, searchPins.selected, searchPins.overnightView, searchPins.listed, searchPins.mode) {
                if (overnightPinsActive) searchPins.listed else pinnedSearchResults(searchPins)
            }
        } else {
            null
        }
    val selectedSearchResult =
        when {
            input.pickingSpot -> null
            overnightPinsActive -> searchPins.focusedOvernightResult
            else -> searchPins?.selected
        }
    val pickSearchResult: (SearchResult) -> Unit = { result ->
        if (search != null && !mapTapBlocked(input.guiding, input.mapTapsBlocked)) {
            if (overnightPinsActive) {
                search.controller.focusOvernightResult(result)
            } else {
                search.controller.select(result)
            }
        }
    }
    val routeKey = routes.routeKey
    MapPinAndRouteOverlays(
        routePoints = routes.routePoints,
        routeKey = routeKey,
        routeDrawn = routeLineDrawn(routes.drawnRoute, routeKey),
        onRouteDrawn = { routes.onDrawnRouteChange(routeKey) },
        alternativeRoutes = if (input.guiding) emptyList() else routes.alternativeRoutes,
        onSelectAlternative = if (input.guiding) null else routes.onSelectAlternative,
        alternativesDark = input.dark || detailLayers.satelliteActive,
        routeStart = routes.routeStart,
        visibleStops = routes.visibleStops,
        throughPoints = routes.throughPoints,
        cameras = routes.cameras,
        onSelectStop = if (input.guiding) null else openTapped,
        markedStep = routes.markedStep,
        locationIndicator = { UserLocationIndicator(input.locationState, routes.estimatedLocation) },
        savedPins = if (pins.collectionData == null) pins.savedPins else emptyList(),
        onSelectSavedPin = select@{ entry ->
            if (mapTapBlocked(input.transitGuiding, input.mapTapsBlocked)) return@select
            input.savedPinJob.value?.cancel()
            val findOverture = input.places?.findOverturePlace
            if (entry.pointPage || osmIdFromUrl(entry.place) != null || findOverture == null) {
                openTapped(entry.toPlaceRef())
            } else {
                val startGen = input.currentLinkedPlace().generation
                input.savedPinJob.value =
                    input.scope.launch {
                        val ovRef = findOverture.invoke(entry.place)
                        if (input.currentLinkedPlace().generation != startGen) return@launch
                        openTapped(ovRef ?: entry.toPlaceRef())
                    }
            }
        },
        pinnedPoint = pins.pinnedPoint,
        grownPin = pins.grownPin,
        onGrownPinChange = pins.onGrownPinChange,
        searchResults = pinnedResults,
        selectedSearchResult = selectedSearchResult,
        pinsUnderPage = pins.pinsUnderPage,
        onSelectSearchResult = pickSearchResult,
        alongRoutePins = pins.alongRoutePins,
        activeFuelGrade = searchPins?.activeFuelGrade,
        overnightView = overnightPinsActive,
        dark = input.dark,
        satellite = detailLayers.satelliteActive,
        transitLine = {
            val departureRun = routes.departureRun
            when {
                routes.selectedTransit != null -> {
                    TransitRouteLine(routes.selectedTransit, dark = input.dark, focusedStop = routes.focusedTransitStop)
                }

                departureRun != null -> {
                    TransitRouteLine(
                        itinerary = departureRun.itinerary,
                        dark = input.dark,
                        focusedStop = departureRun.focusedStop?.point,
                        departureRunMode = true,
                        boardStopIndex = departureRun.boardStopIndex,
                        onSelectStop = routes.onSelectDepartureStop,
                    )
                }
            }
        },
        poiAndDetailLayers = {
            // Under the highlights: a highlighted point is drawn in their place.
            poiBase?.let {
                AddedBasePois(
                    it,
                    dark = input.dark,
                    satellite = detailLayers.satelliteActive,
                    hideTransit = routes.transitVectorActive || routes.transitOverpassCollections != null,
                )
            }
            // Over the base map's points of interest, under the highlights; a Pubky place or a
            // bookmark keeps its own badge.
            if (poiBase != null && MapDetail.Outdoor in pins.shownDetails) {
                val drawn =
                    remember(pubkyPois, pins.savedPins) { categoryUnmarkedIds(emptyList(), null, pubkyPois.highlights, pins.savedPins) }
                OutdoorPins(poiBase, drawn, onSelect = openTapped)
            }
            // On the base map's icons of their places, under its street names, the Pubky highlights and every pin.
            detailLayers.wheelchairPlaces.value?.let { shown ->
                WheelchairPins(shown, under = poiBase?.streetNames, onSelect = { place -> openTapped(place.toPlaceRef()) })
            }
            detailLayers.veganPlaces.value?.let { shown ->
                VeganPins(shown, under = poiBase?.streetNames, onSelect = { place -> openTapped(place.toPlaceRef()) })
            }
            detailLayers.motorhomePlaces.value?.let { shown ->
                MotorhomePins(shown, under = poiBase?.streetNames, onSelect = { place -> openTapped(place.toPlaceRef()) })
            }
            val foraging = input.foraging
            foraging.cellsState.value?.let { shown ->
                ForagingPins(shown, under = poiBase?.streetNames) { cell ->
                    if (foragingPinOpens(input.alongRouteOpen, input.mapTapsBlocked)) foraging.openCell(cell)
                }
            }
            foraging.forestsState.value?.let { shown ->
                ForagingForestPins(shown, under = poiBase?.streetNames) { forest ->
                    if (foragingPinOpens(input.alongRouteOpen, input.mapTapsBlocked)) foraging.openForest(forest)
                }
            }
            foraging.findsState.value?.let { shown ->
                ForagingFindPins(shown, under = poiBase?.streetNames) { find ->
                    if (foragingPinOpens(input.alongRouteOpen, input.mapTapsBlocked)) foraging.openFind(find)
                }
            }
            foraging.pickedCellState.value?.let { picked ->
                ForagingFindPickerPin(picked, under = poiBase?.streetNames)
            }
            MapFuelPins(
                overlayState = pins.mapFuelPins,
                dark = input.dark,
                satellite = detailLayers.satelliteActive,
                onSelect = { place ->
                    if (!mapTapBlocked(input.transitGuiding, input.mapTapsBlocked)) openTapped(place)
                },
            )
            if (poiBase != null && pubkyPois.highlights.isNotEmpty()) {
                PubkyPoiHighlights(
                    poiBase,
                    pubkyPois,
                    poiTiles.icons,
                    dark = input.dark,
                    satellite = detailLayers.satelliteActive,
                    onSelect = { place -> openTapped(place.toPlaceRef()) },
                    onDrawnSources = { poiTiles.drawnSources = it },
                )
            }
            val onClusterTap =
                if (mapTapBlocked(input.guiding || input.transitGuiding, input.mapTapsBlocked)) null else pins.onClusterTarget
            if (pubkyPois.dots.isNotEmpty()) {
                MapPlacesPins(
                    pubkyPois,
                    onSelect = { place -> openTapped(place.toPlaceRef()) },
                    onCluster = onClusterTap,
                )
            }
            // Above the Pubky places, under the track's waypoints and the bookmarks.
            val btcPlaces = detailLayers.btcMapPlaces.value
            val btcOsmPlaces = detailLayers.bitcoinOsmPlaces.value
            if (btcPlaces != null || btcOsmPlaces != null) {
                BitcoinPins(
                    places = btcPlaces.orEmpty(),
                    osmPlaces = btcOsmPlaces.orEmpty(),
                    onSelect = { place -> place.toPlaceRef()?.let(openTapped) },
                    onCluster = onClusterTap,
                )
            }
            // The open track's waypoints: above the Pubky places, under the bookmarks and the opened place's pin.
            routes.shownTrack?.waypoints?.takeIf { it.isNotEmpty() }?.let { waypoints ->
                TrackWaypoints(
                    waypoints,
                    font = poiBase?.font,
                    dark = input.dark || detailLayers.satelliteActive,
                    onSelect = { waypoint -> openTapped(waypointPlace(waypoint)) },
                )
            }
            // Typed posts' current conditions and active hazards (experimental): composed only while their switch is on.
            val typed = input.places?.typed
            if (input.writes.typedPosts && typed != null) {
                TypedConditionDots(typed, input.writes.controller) { dot ->
                    openTapped(
                        PlaceRef(uri = dot.place, name = null, point = dot.point, osm = osmIdFromUrl(dot.place), source = PlaceSource.Map),
                    )
                }
                TypedHazardDots(
                    typed = typed,
                    writes = input.writes.controller,
                    allowSpeedCameras = input.writes.hazardSpeedCameras,
                    allowPolice = input.writes.hazardPolice,
                ) { dot ->
                    openTapped(
                        PlaceRef(uri = dot.place, name = null, point = dot.point, osm = osmIdFromUrl(dot.place), source = PlaceSource.Map),
                    )
                }
            }
        },
        collectionPins = {
            when (val shownList = pins.collectionData) {
                is ShownPlaceList.Collection -> CollectionPins(shownList.places, onSelect = pins.onCollectionPinSelect)
                is ShownPlaceList.Bookmarks -> BookmarksMapPins(shownList.places, onSelect = pins.onCollectionPinSelect)
                null -> Unit
            }
        },
        categoryPins = {
            val category = searchPins?.categoryOnMap
            if (poiBase != null && category != null) {
                val pinned =
                    remember(searchPins.results, searchPins.selected, searchPins.hiddenTooShortOsmIds, pubkyPois, pins.savedPins) {
                        categoryUnmarkedIds(
                            searchPins.results,
                            searchPins.selected,
                            pubkyPois.highlights,
                            pins.savedPins,
                            searchPins.hiddenTooShortOsmIds,
                        )
                    }
                CategoryPins(poiBase, category, pinned, onSelect = pickSearchResult)
            }
        },
    )
    AlongRoutePins(
        pinsState = pins.alongRoutePins,
        dark = input.dark,
        satellite = detailLayers.satelliteActive,
    )
}

private val EmptyAlongRoutePinsState: State<AlongRoutePinsState?> = mutableStateOf(null)

@Composable
private fun SearchResultsAndCategoryLayers(
    searchResults: List<SearchResult>?,
    selectedSearchResult: SearchResult?,
    pinsUnderPage: Boolean,
    onSelectSearchResult: (SearchResult) -> Unit,
    categoryPins: @Composable () -> Unit,
    alongRoutePins: State<AlongRoutePinsState?>,
    activeFuelGrade: FuelGrade? = null,
    overnightView: Boolean = false,
    dark: Boolean = false,
    satellite: Boolean = false,
    nowEpochSec: Long? = null,
    nowClock: () -> Instant = { Clock.System.now() },
) {
    if (alongRoutePins.value != null) return
    if (searchResults != null) {
        categoryPins()
        // They come in again each time the results come on the map from a phone's search page.
        SearchPins(
            searchResults,
            selectedSearchResult,
            shownKey = pinsUnderPage,
            onSelect = onSelectSearchResult,
            activeFuelGrade = activeFuelGrade,
            dark = dark,
            satellite = satellite,
            nowEpochSec = nowEpochSec,
            nowClock = nowClock,
            overnightView = overnightView,
        )
    }
}

/**
 * Draws active route lines, the user location dot, POI/saved/place/search pins, and route
 * start/stop/step markers in z-order.
 */
@Composable
fun MapPinAndRouteOverlays(
    routePoints: List<GeoPoint>?,
    routeKey: String?,
    routeDrawn: Boolean,
    onRouteDrawn: () -> Unit,
    routeStart: GeoPoint?,
    visibleStops: Pair<List<RouteStop>, Int>,
    onSelectStop: ((PlaceRef) -> Unit)?,
    markedStep: GeoPoint?,
    savedPins: List<SavedEntry>,
    onSelectSavedPin: (SavedEntry) -> Unit,
    pinnedPoint: GeoPoint?,
    grownPin: String?,
    onGrownPinChange: (String?) -> Unit,
    searchResults: List<SearchResult>?,
    selectedSearchResult: SearchResult?,
    pinsUnderPage: Boolean,
    onSelectSearchResult: (SearchResult) -> Unit,
    activeFuelGrade: FuelGrade? = null,
    overnightView: Boolean = false,
    dark: Boolean = false,
    satellite: Boolean = false,
    nowEpochSec: Long? = null,
    nowClock: () -> Instant = { Clock.System.now() },
    transitLine: @Composable () -> Unit = {},
    locationIndicator: @Composable () -> Unit = {},
    poiAndDetailLayers: @Composable () -> Unit = {},
    collectionPins: @Composable () -> Unit = {},
    categoryPins: @Composable () -> Unit = {},
    alternativeRoutes: List<AlternativeRouteOption> = emptyList(),
    onSelectAlternative: ((Int) -> Unit)? = null,
    alternativesDark: Boolean = false,
    throughPoints: List<GeoPoint> = emptyList(),
    cameras: List<RouteCamera> = emptyList(),
    alongRoutePins: State<AlongRoutePinsState?> = EmptyAlongRoutePinsState,
) {
    // Under the chosen route line, location dot and every pin.
    if (routePoints != null && routeKey != null) {
        if (alternativeRoutes.isNotEmpty()) {
            RouteAlternativeLines(
                alternatives = alternativeRoutes,
                selectedPoints = routePoints,
                onSelect = onSelectAlternative,
            )
        }
        RouteLine(
            routePoints,
            route = routeKey,
            drawn = routeDrawn,
            onDrawn = onRouteDrawn,
        )
        RouteThroughDots(throughPoints)
        RouteCameraMarks(cameras)
        if (alternativeRoutes.isNotEmpty()) {
            RouteAlternativeLabels(
                alternatives = alternativeRoutes,
                dark = alternativesDark,
                onSelect = onSelectAlternative,
            )
        }
    }
    transitLine()
    locationIndicator()
    poiAndDetailLayers()
    // Above the Pubky places, under the opened place's pin (drawn on a saved place when it is opened).
    collectionPins()
    if (savedPins.isNotEmpty()) {
        SavedPins(
            savedPins,
            onSelect = onSelectSavedPin,
        )
    }
    pinnedPoint?.let { point ->
        PlacePin(point, grown = grownPin == point.pinKey(), onGrown = { onGrownPinChange(point.pinKey()) })
    }
    SearchResultsAndCategoryLayers(
        searchResults = searchResults,
        selectedSearchResult = selectedSearchResult,
        pinsUnderPage = pinsUnderPage,
        onSelectSearchResult = onSelectSearchResult,
        categoryPins = categoryPins,
        alongRoutePins = alongRoutePins,
        activeFuelGrade = activeFuelGrade,
        overnightView = overnightView,
        dark = dark,
        satellite = satellite,
        nowEpochSec = nowEpochSec,
        nowClock = nowClock,
    )
    // Active route markers sit above search, category, saved, and place pins so stop badges stay readable.
    routeStart?.let { RouteStartMark(it) }
    RouteStopPins(visibleStops.first, firstNumber = visibleStops.second, onSelect = onSelectStop)
    markedStep?.let { RouteStepMark(it) }
}

/** Sentinel key in [MapRouteUiState.uncoveredMapState] for the phone results sheet's uncovered map room. */
internal const val RESULTS_UNCOVERED_KEY = "search:results"

/**
 * Whether the Overnight view offers Add a spot ([AddSpotUi]): its results are shown, places can be
 * opened and no route is guiding. Where it is not, a pin being placed is taken away.
 */
internal fun addSpotOffered(
    search: SearchState?,
    placesAvailable: Boolean,
    guiding: Boolean,
): Boolean = search != null && search.overnightView && search.mode == SearchMode.Results && placesAvailable && !guiding

/**
 * Whether **Add a missing place** on the page of [shownUri] is for a place to sleep: the page is the Overnight
 * view's Add a spot pick ([SearchController.selectSpot]), so the form lists the overnight place types first.
 */
internal fun addsOvernightPlace(
    search: SearchState?,
    shownUri: String?,
): Boolean =
    search != null && search.overnightView && search.mode == SearchMode.Selected && shownUri != null &&
        search.selected?.place?.uri == shownUri

/** Which owner key tags an uncovered map room reported by [MapScreen]: an open place/route, a collection, or open search results. */
internal fun uncoveredMapTargetKey(
    placeUri: String?,
    collectionKey: String?,
    searchOpen: Boolean,
): String? = placeUri ?: collectionKey ?: RESULTS_UNCOVERED_KEY.takeIf { searchOpen }

/** Mutable UI states for [MapRoute] and [MapRouteOverlaysAndScreen], remembered once per map route. */
@Stable
class MapRouteUiState(
    val tappedState: MutableState<PlaceRef?>,
    val routeHostPlaceState: MutableState<PlaceRef?>,
    val choosingEndState: MutableState<RouteEndChoice?>,
    val pickingMapEndState: MutableState<RouteEndChoice?>,
    val pickingAreaState: MutableState<Boolean>,
    val trackMarkState: MutableState<TrackMarkAt?>,
    val savedPinJobState: MutableState<Job?>,
    val onMapRoutePickState: MutableState<((PlaceRef) -> Unit)?>,
    val guidedTappedPlaceState: MutableState<PlaceRef?>,
    val alongRouteOpenState: MutableState<Boolean> = mutableStateOf(false),
    val alongRoutePinsState: MutableState<AlongRoutePinsState?> = mutableStateOf(null),
    val mapDataShown: MutableState<Boolean>,
    val uncoveredMapState: MutableState<Pair<String, DpRect>?>,
    val sheetAtTopState: MutableState<Boolean>,
    val cardCoverState: MutableState<Dp?>,
    val trackCardPlacedForState: MutableLongState,
    val sheetMovedState: MutableState<Boolean>,
    val collectionLinkedGenState: MutableState<Int?> = mutableStateOf(null),
    val browsingDepartureStopState: MutableState<PlaceRef?> = mutableStateOf(null),
    val centeredBrowsedStopKeyState: MutableState<String?> = mutableStateOf(null),
    val departureBackStackState: MutableState<List<DepartureBackEntry>> = mutableStateOf(emptyList()),
    val activeDepartureHostState: MutableState<DepartureActiveHost?> = mutableStateOf(null),
    val activeDepartureRestoreState: MutableState<DepartureRunRestore?> = mutableStateOf(null),
    val departureRunSheetStopState: MutableState<SheetStop?> = mutableStateOf(null),
    val pendingPlaceStopRestoreState: MutableState<Pair<String, SheetStop>?> = mutableStateOf(null),
    val currentPlaceSheetStopState: MutableState<Pair<String, SheetStop>?> = mutableStateOf(null),
    val pendingDepartureScrollState: MutableState<DeparturePendingScroll?> = mutableStateOf(null),
    val currentPlaceScrollState: MutableState<Pair<String, Int>?> = mutableStateOf(null),
    val pendingCameraRestoreState: MutableState<SavedCameraView?> = mutableStateOf(null),
    val suppressAutoCentreUriState: MutableState<String?> = mutableStateOf(null),
    val lastSwitchedOnDetailState: MutableState<MapDetail?> = mutableStateOf(null),
    val outdoorDrawnState: MutableState<Boolean?> = mutableStateOf(null),
    val streetPhotosDrawnState: MutableState<Boolean?> = mutableStateOf(null),
    val transitReloadTokenState: MutableIntState = mutableIntStateOf(0),
    val transitVectorDrawnState: MutableState<Boolean?> = mutableStateOf(null),
    val tappedTransitRouteState: MutableState<TappedTransitRoute?> = mutableStateOf(null),
    val tappedTransitRouteDetailsState: MutableState<TransitVectorRouteDetails?> = mutableStateOf(null),
    val transitRouteSheetStopState: MutableState<SheetStop?> = mutableStateOf(null),
    val focusedTransitVectorStopState: MutableState<GeoPoint?> = mutableStateOf(null),
    val mapFuelOverlayState: MutableState<MapFuelOverlayState> = mutableStateOf(MapFuelOverlayState()),
    val selectedEmissionZoneState: MutableState<MapEmissionZoneDetail?> = mutableStateOf(null),
    val routeDragActiveState: MutableState<RouteDragActive?> = mutableStateOf(null),
    val routeThroughRemoveIndexState: MutableState<Int?> = mutableStateOf(null),
    val onOvernightDirectionsState: MutableState<(to.pubky.maps.search.SearchResult) -> Unit> = mutableStateOf({}),
    /** Whether the pin of the Overnight view's Add a spot is being placed ([AddSpotUi]). */
    val pickingSpotState: MutableState<Boolean> = mutableStateOf(false),
    /** Currently active map theme (e.g. [MapTheme.Nature]), null when on the normal map. */
    val activeThemeState: MutableState<MapTheme?> = mutableStateOf(null),
    /** Sheet stop for the open theme's bottom sheet on phones. */
    val themeSheetStopState: MutableState<SheetStop> = mutableStateOf(SheetStop.Lowest),
) {
    val pickingArea: Boolean get() = pickingAreaState.value

    /** While an area or the spot of Add a spot is picked, a tap or long-press on the map opens nothing. */
    val mapTapsBlocked: Boolean get() = pickingAreaState.value || pickingSpotState.value

    fun roomsOf(uri: String): Flow<DpRect?> = snapshotFlow { uncoveredMapState.value?.takeIf { it.first == uri }?.second }

    fun pageRoomsOf(uri: String): Flow<PageRoom?> =
        snapshotFlow {
            uncoveredMapState.value
                ?.takeIf { it.first == uri }
                ?.second
                ?.let { PageRoom(it, sheetAtTopState.value) }
        }
}

@Composable
fun rememberMapRouteUiState(): MapRouteUiState {
    val tappedState = rememberSaveable(stateSaver = PlaceRefSaver) { mutableStateOf<PlaceRef?>(null) }
    val routeHostPlaceState = rememberSaveable(stateSaver = PlaceRefSaver) { mutableStateOf<PlaceRef?>(null) }
    val choosingEndState = rememberSaveable(stateSaver = RouteEndChoiceSaver) { mutableStateOf<RouteEndChoice?>(null) }
    val pickingMapEndState = rememberSaveable(stateSaver = RouteEndChoiceSaver) { mutableStateOf<RouteEndChoice?>(null) }
    val pickingAreaState = remember { mutableStateOf(false) }
    val pickingSpotState = rememberSaveable { mutableStateOf(false) }
    val trackMarkState = rememberSaveable(stateSaver = TrackMarkAtSaver) { mutableStateOf<TrackMarkAt?>(null) }
    val savedPinJobState = remember { mutableStateOf<Job?>(null) }
    val onMapRoutePickState = remember { mutableStateOf<((PlaceRef) -> Unit)?>(null) }
    val guidedTappedPlaceState = remember { mutableStateOf<PlaceRef?>(null) }
    val mapDataShown = rememberSaveable { mutableStateOf(false) }
    val uncoveredMapState = remember { mutableStateOf<Pair<String, DpRect>?>(null) }
    val sheetAtTopState = remember { mutableStateOf(false) }
    val cardCoverState = remember { mutableStateOf<Dp?>(null) }
    val trackCardPlacedForState = remember { mutableLongStateOf(-1L) }
    val sheetMovedState = remember { mutableStateOf(false) }
    val collectionLinkedGenState = rememberSaveable(linkedGenerationProcessToken) { mutableStateOf<Int?>(null) }
    val browsingDepartureStopState = rememberSaveable(stateSaver = PlaceRefSaver) { mutableStateOf<PlaceRef?>(null) }
    val centeredBrowsedStopKeyState = rememberSaveable { mutableStateOf<String?>(null) }
    val departureBackStackState = rememberSaveable(stateSaver = DepartureBackStackSaver) { mutableStateOf(emptyList()) }
    val activeDepartureHostState = rememberSaveable(stateSaver = DepartureActiveHostSaver) { mutableStateOf<DepartureActiveHost?>(null) }
    val activeDepartureRestoreState =
        rememberSaveable(stateSaver = DepartureRunRestoreSaver) { mutableStateOf<DepartureRunRestore?>(null) }
    val departureRunSheetStopState = rememberSaveable { mutableStateOf<SheetStop?>(null) }
    val pendingPlaceStopRestoreState = remember { mutableStateOf<Pair<String, SheetStop>?>(null) }
    val currentPlaceSheetStopState = remember { mutableStateOf<Pair<String, SheetStop>?>(null) }
    val pendingDepartureScrollState = remember { mutableStateOf<DeparturePendingScroll?>(null) }
    val currentPlaceScrollState = remember { mutableStateOf<Pair<String, Int>?>(null) }
    val pendingCameraRestoreState = remember { mutableStateOf<SavedCameraView?>(null) }
    val suppressAutoCentreUriState = remember { mutableStateOf<String?>(null) }
    val lastSwitchedOnDetailState = remember { mutableStateOf<MapDetail?>(null) }
    val outdoorDrawnState = remember { mutableStateOf<Boolean?>(null) }
    val streetPhotosDrawnState = remember { mutableStateOf<Boolean?>(null) }
    val transitReloadTokenState = remember { mutableIntStateOf(0) }
    val transitVectorDrawnState = remember { mutableStateOf<Boolean?>(null) }
    val tappedTransitRouteState = remember { mutableStateOf<TappedTransitRoute?>(null) }
    val tappedTransitRouteDetailsState = remember { mutableStateOf<TransitVectorRouteDetails?>(null) }
    val transitRouteSheetStopState = remember { mutableStateOf<SheetStop?>(null) }
    val focusedTransitVectorStopState = remember { mutableStateOf<GeoPoint?>(null) }
    val selectedEmissionZoneState = remember { mutableStateOf<MapEmissionZoneDetail?>(null) }
    val activeThemeState = rememberSaveable(stateSaver = MapThemeSaver) { mutableStateOf<MapTheme?>(null) }
    val themeSheetStopState = rememberSaveable { mutableStateOf(SheetStop.Lowest) }
    return remember(
        tappedState,
        routeHostPlaceState,
        choosingEndState,
        pickingMapEndState,
        pickingAreaState,
        pickingSpotState,
        trackMarkState,
        savedPinJobState,
        onMapRoutePickState,
        guidedTappedPlaceState,
        mapDataShown,
        uncoveredMapState,
        sheetAtTopState,
        cardCoverState,
        trackCardPlacedForState,
        sheetMovedState,
        collectionLinkedGenState,
        browsingDepartureStopState,
        centeredBrowsedStopKeyState,
        departureBackStackState,
        activeDepartureHostState,
        activeDepartureRestoreState,
        departureRunSheetStopState,
        pendingPlaceStopRestoreState,
        currentPlaceSheetStopState,
        pendingDepartureScrollState,
        currentPlaceScrollState,
        pendingCameraRestoreState,
        suppressAutoCentreUriState,
        lastSwitchedOnDetailState,
        outdoorDrawnState,
        streetPhotosDrawnState,
        transitReloadTokenState,
        transitVectorDrawnState,
        tappedTransitRouteState,
        tappedTransitRouteDetailsState,
        transitRouteSheetStopState,
        focusedTransitVectorStopState,
        selectedEmissionZoneState,
    ) {
        MapRouteUiState(
            tappedState = tappedState,
            routeHostPlaceState = routeHostPlaceState,
            choosingEndState = choosingEndState,
            pickingMapEndState = pickingMapEndState,
            pickingAreaState = pickingAreaState,
            pickingSpotState = pickingSpotState,
            trackMarkState = trackMarkState,
            savedPinJobState = savedPinJobState,
            onMapRoutePickState = onMapRoutePickState,
            guidedTappedPlaceState = guidedTappedPlaceState,
            mapDataShown = mapDataShown,
            uncoveredMapState = uncoveredMapState,
            sheetAtTopState = sheetAtTopState,
            cardCoverState = cardCoverState,
            trackCardPlacedForState = trackCardPlacedForState,
            sheetMovedState = sheetMovedState,
            collectionLinkedGenState = collectionLinkedGenState,
            browsingDepartureStopState = browsingDepartureStopState,
            centeredBrowsedStopKeyState = centeredBrowsedStopKeyState,
            departureBackStackState = departureBackStackState,
            activeDepartureHostState = activeDepartureHostState,
            activeDepartureRestoreState = activeDepartureRestoreState,
            departureRunSheetStopState = departureRunSheetStopState,
            pendingPlaceStopRestoreState = pendingPlaceStopRestoreState,
            currentPlaceSheetStopState = currentPlaceSheetStopState,
            pendingDepartureScrollState = pendingDepartureScrollState,
            currentPlaceScrollState = currentPlaceScrollState,
            pendingCameraRestoreState = pendingCameraRestoreState,
            suppressAutoCentreUriState = suppressAutoCentreUriState,
            lastSwitchedOnDetailState = lastSwitchedOnDetailState,
            outdoorDrawnState = outdoorDrawnState,
            streetPhotosDrawnState = streetPhotosDrawnState,
            transitReloadTokenState = transitReloadTokenState,
            transitVectorDrawnState = transitVectorDrawnState,
            tappedTransitRouteState = tappedTransitRouteState,
            tappedTransitRouteDetailsState = tappedTransitRouteDetailsState,
            transitRouteSheetStopState = transitRouteSheetStopState,
            focusedTransitVectorStopState = focusedTransitVectorStopState,
            selectedEmissionZoneState = selectedEmissionZoneState,
            activeThemeState = activeThemeState,
            themeSheetStopState = themeSheetStopState,
        )
    }
}

private val MapThemeSaver: androidx.compose.runtime.saveable.Saver<MapTheme?, String> =
    androidx.compose.runtime.saveable.Saver(
        save = { it?.key.orEmpty() },
        restore = { it.takeIf(String::isNotEmpty)?.let(MapTheme::fromKey) },
    )

@Stable
internal class MapRouteOverlaysContext(
    val servers: ServerLists,
    val onOpenYou: () -> Unit,
    val you: AccountUser?,
    val updates: MapUpdateConfig,
    val health: MapMissingServices,
    val links: MapLinkConfig,
    val search: SearchServices?,
    val places: PlaceServices?,
    val openIn: OpenInApps?,
    val writes: MapWriteConfig,
    val onReportProblem: ((NoteTarget) -> Unit)?,
    val onOpenStreetView: (StreetViewStart) -> Unit,
    val offline: OfflineMaps?,
    val onDownloadStarted: () -> Unit,
    val voiceGuidance: Boolean,
    val onVoiceGuidanceChange: (Boolean) -> Unit,
    val tracks: MapTrackConfig,
    val zoomButtons: Boolean,
    val regions: MapRegionConfig,
    val mushroomPickingBans: Boolean,
    val onOpenMushroomPickingBans: () -> Unit,
    val onPickRouteBookmark: ((RouteEndChoice) -> Unit)?,
    val voiceQueryInput: VoiceQueryInput?,
    val lastRoute: LastRouteStore? = null,
    val guidanceBackground: GuidanceBackground? = null,
    val layers: MapLayerConfig = MapLayerConfig(),
    val startView: MapView? = null,
)

@Stable
internal class MapRouteMapState(
    val scope: CoroutineScope,
    val connected: Boolean,
    val restState: MutableState<MapRestView?>,
    val areas: List<AreaBounds>,
    val sources: List<ServerEntry>,
    val fallback: StyleFallback,
    val styleRetry: MapStyleRetry,
    val locationState: LocationState,
    val mapState: MapState,
    val moves: CameraMoves,
    val chrome: MapChromeState,
    val snackbarHostState: SnackbarHostState,
    val myLocation: () -> Unit,
    val layerChoice: MapLayerChoice,
    val layerState: MapPlacesState?,
    val pubkyPlaces: List<MapPlace>,
    val own: OwnData?,
    val hasWriteController: Boolean = true,
    val collectionData: ShownPlaceList?,
    val onCollectionPinSelect: MutableState<(CollectionMapPlace) -> Unit>,
    val foraging: ForagingMapState,
    val detailLayers: MapDetailLayers,
    val transitVectorActive: Boolean = false,
    val transitReloadToken: Int = 0,
    val transitVectorRemoteFailed: Boolean = false,
    val onTransitStopSelect: MutableState<(TransitVectorStop) -> Unit> = mutableStateOf({}),
    val layerHeld: MutableState<Boolean>,
    val heldDetailsPendingMove: MutableState<Set<MapDetail>>,
    val poiTiles: PoiTiles,
    val satelliteWindow: MutableState<SatelliteLayerWindow?>,
    val emissionZoneMapData: EmissionZoneMapData = EmptyEmissionZoneMapData,
)

@Stable
internal class MapRouteSessionState(
    val searchState: SearchState?,
    val selected: SearchResult?,
    val mapSearch: MapSearch?,
    val searchOpen: Boolean,
    val startController: SearchController?,
    val directions: DirectionsController?,
    val directionsState: Directions?,
    val foundRoute: RouteStatus.Found?,
    val foundTransit: RouteStatus.TransitFound?,
    val guiding: Boolean,
    val transitGuiding: Boolean,
    val shown: ShownPlace?,
    val linkedShownPlace: PlaceRef?,
    val linkOpening: Boolean,
    val mapDirections: MapDirectionsState,
    val directionsUi: DirectionsUi? = mapDirections.directionsUi,
    val openTapped: (PlaceRef) -> Unit,
    val openMapPlace: (PlaceRef) -> Unit,
)

@Stable
private class MapRouteScreenSlots(
    val placePage: PlacePageSlot?,
    val guidance: GuidanceUi?,
    val plannedAlongSearch: GuidanceSearchUi?,
    val startSearch: StartSearch?,
    val areaPicker: AreaPickerUi?,
    val pickedForagingCell: ForagingFindCell?,
    val update: UpdateNotice?,
    val collectionSlot: PlacePageSlot?,
    val trackSlot: PlacePageSlot?,
    val transitRouteSlot: PlacePageSlot?,
    val themeUi: MapThemeUi?,
    val satellite: SatelliteImageryState,
    val mapCredits: List<AttributionLink>,
    val regionsUi: MapRegionsUi?,
)

/**
 * Composes the map's sheets, prompts, foraging/track effects, credits and [MapRouteScreen] while
 * keeping [MapRoute]'s camera and search state outside this slot scope.
 */
@Composable
internal fun MapRouteOverlaysAndScreen(
    context: MapRouteOverlaysContext,
    ui: MapRouteUiState,
    map: MapRouteMapState,
    session: MapRouteSessionState,
) {
    val dark = isAppDark
    val places = context.places
    val search = context.search
    val writes = context.writes
    val links = context.links
    val regions = context.regions
    val servers = context.servers
    val directions = session.directions
    val directionsState = session.directionsState
    val shown = session.shown
    val selected = session.selected
    val linkedPlace = links.linkedPlace
    val currentLinkedPlace by rememberUpdatedState(linkedPlace)
    val startDirections = session.mapDirections.startDirections
    val directionsUi = session.directionsUi
    val openLink = rememberSafeLinkOpener()
    DepartureRunDirectionsSyncEffect(
        directionsPlaceUri = directionsState?.placeUri,
        ui = ui,
        closeSearch = { search?.controller?.close() },
        closeLinkedPlace = links.onClosePlace,
        departures = places?.departures,
    )
    val departureRunConfig =
        rememberDepartureRunSlotConfig(
            places = places,
            shown = shown,
            linkOpening = session.linkOpening,
            hasDirections = directionsState != null,
            ui = ui,
            mapState = map.mapState,
            moves = map.moves,
            onOpenLink = openLink,
        )
    val placePage =
        places?.let {
            rememberPlacePage(
                it,
                shown,
                session.mapSearch?.userLocation,
                links.onSharePlace,
                context.openIn,
                writes.controller,
                writes.photos,
                writes.photoLocationsPublic,
                writes.onWrite,
                writes.onSignInAgainForTypedPosts,
                startDirections,
                directionsUi,
                onAddToRoute =
                    directions?.takeIf { directionsState != null && directionsState.canAddStop && !directionsState.guiding }?.let { dir ->
                        { picked, title, point ->
                            dir.addStop(RouteStop(picked.uri, point, title, picked.osm))
                            search?.controller?.close()
                            links.onClosePlace()
                            ui.tappedState.value = ui.routeHostPlaceState.value
                        }
                    },
                onAddThroughToRoute =
                    directions
                        ?.takeIf {
                            directionsState != null &&
                                !directionsState.guiding &&
                                directionsState.mode != TravelMode.Transit &&
                                directionsState.status is RouteStatus.Found &&
                                directionsState.canAddThroughPoint
                        }?.let { dir ->
                            { point ->
                                search?.controller?.close()
                                links.onClosePlace()
                                ui.tappedState.value = ui.routeHostPlaceState.value
                                dir.addThroughPoint(point) { outcome ->
                                    handleRouteDragOutcome(
                                        outcome = outcome,
                                        actionMessage = "Route updated",
                                        directions = dir,
                                        snackbarHostState = map.snackbarHostState,
                                        scope = map.scope,
                                    )
                                }
                            }
                        },
                context.onReportProblem,
                onEditOsmPlace = writes.onEditOsmPlace,
                onAddOsmPlace =
                    writes.onAddOsmPlace?.let { open ->
                        { point: GeoPoint -> open(point, addsOvernightPlace(session.searchState, shown?.place?.uri)) }
                    },
                onNotHere =
                    shown?.place?.takeIf { it.source == PlaceSource.Overture }?.overtureId?.let { ovId ->
                        {
                            val fromSearch = selected?.place?.overtureId == ovId
                            writes.controller?.hideOverture(ovId)
                            search?.controller?.hideOverture(ovId)
                            if (!fromSearch) shown.onClose()
                            map.scope.launch {
                                map.snackbarHostState.currentSnackbarData?.dismiss()
                                val result =
                                    map.snackbarHostState.showSnackbar(
                                        message = "Hidden from offline search",
                                        actionLabel = "Undo",
                                        duration = SnackbarDuration.Long,
                                    )
                                if (result == SnackbarResult.ActionPerformed) {
                                    writes.controller?.unhideOverture(ovId)
                                    search?.controller?.unhideOverture(ovId)
                                }
                            }
                        }
                    },
                onOpenStreetView = context.onOpenStreetView,
                typedPosts = writes.typedPosts,
                typedPostsGrant = writes.typedPostsGrant,
                opening = session.linkOpening,
                offlineMode = regions.offlineMode,
                nexusServers = servers[Service.Nexus].map { it.url },
                departureRun = departureRunConfig,
                hazardSpeedCameras = writes.hazardSpeedCameras,
                hazardPolice = writes.hazardPolice,
            ) {
                ui.sheetMovedState.value = true
            }
        }
    // After the place page: its Back (close the place) is composed first, so guidance's Back (end the
    // guidance) is the one composed last and gets the system back also when both come in one pass
    // (the activity recreated while guiding).
    val currentOpenPage =
        places
            ?.pages
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val pageTitle =
        currentOpenPage
            ?.takeIf { it.place.uri == directionsState?.placeUri }
            ?.title
    val guidancePlaceName =
        directionsState?.placeName?.takeIf { directionsState.isSavedRoute }
            ?: if (directionsState?.reversed == true) {
                directionsState.from?.name ?: "your location"
            } else {
                pageTitle ?: shown?.place?.title ?: "the place"
            }
    val alongController =
        directions?.let { rememberAlongRouteController(search?.alongRoute, it) }
    val guidance =
        directions?.let {
            rememberGuidance(
                it,
                directionsState,
                guidancePlaceName,
                map.locationState,
                map.mapState,
                map.moves,
                voice = context.voiceGuidance,
                onVoiceChange = context.onVoiceGuidanceChange,
                offlineMode = regions.offlineMode,
                alongRouteSearch = search?.alongRoute,
                sharedAlongController = alongController,
                voiceInput = context.voiceQueryInput,
                guidedTappedPlace = ui.guidedTappedPlaceState.value,
                onClearGuidedTappedPlace = { ui.guidedTappedPlaceState.value = null },
                snackbarHostState = map.snackbarHostState,
                guidanceBackground = context.guidanceBackground,
                writes = writes.controller,
                typedPosts = writes.typedPosts,
                typedPostsGrant = writes.typedPostsGrant,
                allowSpeedCameraHazards = writes.hazardSpeedCameras,
                allowPoliceHazards = writes.hazardPolice,
            )
        }
    val plannedAlongSearch =
        directions?.let {
            rememberPlannedAlongRouteSearch(
                directions = it,
                open = directionsState,
                shownUri = shown?.place?.uri,
                choosingEnd = ui.choosingEndState.value,
                pickingMapEnd = ui.pickingMapEndState.value,
                alongController = alongController,
                mapState = map.mapState,
            )
        }
    SideEffect { publishAlongRouteState(ui, guidance?.alongRouteSearch ?: plannedAlongSearch) }
    // After the place page and the map's search: its Back (close the start search) is composed last.
    val startController = session.startController
    val startSearch =
        if (search != null && startController != null && directions != null) {
            rememberStartSearch(
                controller = startController,
                recents = search.recents,
                directions = directions,
                open = directionsState?.takeIf { it.placeUri == shown?.place?.uri },
                choosing = ui.choosingEndState.value,
                onDone = { ui.choosingEndState.value = null },
                mapState = map.mapState,
                userLocation =
                    map.locationState.lastLocation
                        ?.position
                        ?.let { GeoPoint(it.latitude, it.longitude) },
                // Places from the offline maps are the map's own data, as for the map's search.
                creditsFor = { searchCredits(servers, it) },
                // Another place in this place's stead: its page opens with directions the same way round.
                onPickPlace = { picked ->
                    val next = directionsForPickedPlace(picked.place, directionsState)
                    if (next != null && startDirections != null) {
                        session.openTapped(picked.place)
                        startDirections(
                            next.uri,
                            next.to,
                            next.osm,
                            next.reversed,
                            directionsState?.stops.orEmpty(),
                            throughPointsForNewPlace(directionsState),
                        )
                    }
                },
                onYourLocation = {
                    val open = directionsState
                    if (open != null && startDirections != null) {
                        directions.leaveStart()
                        // From a chosen start to the user: the points on the way from the old start go.
                        val through = if (open.from != null) throughPointsForNewStart(open) else open.throughPoints
                        startDirections(open.placeUri, open.place, open.placeOsm, open.reversed, open.stops, through)
                    }
                },
                onOpenBookmarks = context.onPickRouteBookmark,
                onChooseOnMap = { choice -> ui.pickingMapEndState.value = choice },
                onOvernightNearEvening =
                    alongController?.let { controller ->
                        { open ->
                            controller.pickTile(
                                to.pubky.maps.search.AlongRouteTile.Overnight,
                                open,
                                nearEvening = true,
                            )
                        }
                    },
            )
        } else {
            null
        }
    // The area on screen goes offline in the style on screen and the other theme's of the same server.
    val areaPicker =
        context.offline?.let {
            rememberAreaPicker(
                offline = it,
                mapState = map.mapState,
                styleUrls = listOfNotNull(map.fallback.current?.url, map.fallback.otherTheme(servers.mapStyles(!dark))?.url),
                onDownloadStarted = context.onDownloadStarted,
            )
        }
    val foraging = map.foraging
    LaunchedEffect(areaPicker != null) {
        if (areaPicker == null) return@LaunchedEffect
        search?.controller?.close()
        links.onClosePlace()
        ui.tappedState.value = null
        ui.selectedEmissionZoneState.value = null
        foraging.clearSelection()
    }
    val activeTheme = ui.activeThemeState.value
    val centerLat = map.restState.value?.lat ?: context.startView?.lat ?: map.mapState.cameraPosition.center.latitude
    val centerLon = map.restState.value?.lon ?: context.startView?.lon ?: map.mapState.cameraPosition.center.longitude
    val centerCell = foragingCellOf(centerLat, centerLon)
    val themeRegionCell =
        if (activeTheme == MapTheme.Nature && map.layerChoice.usable && !(foraging.layerState?.zoomedOut == true)) {
            foraging.activeCell ?: centerCell
        } else {
            null
        }
    val pickedForagingCell =
        foragingIdleEffects(
            mapState = map.mapState,
            places = places,
            servers = servers,
            foraging = foraging,
            online = map.layerChoice.usable,
            layerHeld = map.layerHeld,
            areaPickerOpen = areaPicker != null,
            typedPosts = writes.typedPosts,
            writes = writes.controller,
            regionCellOverride = themeRegionCell,
        )
    // An offline map's area the user asked to see (its row in Offline maps): the map frames it, with no
    // place open over it, above an open track's card as a track's fit does. The move waits for the map,
    // attached again on the way back from Settings, to have a viewport; it is taken then, before the
    // move, so a rotation during the move does not move again, and one before it still moves.
    val trackOpen by rememberUpdatedState(context.tracks.track)
    LaunchedEffect(context.offline, map.mapState) {
        context.offline?.areaToShow?.filterNotNull()?.collectLatest { area ->
            clearDepartureRunNavigation(ui, places?.departures)
            links.onClosePlace()
            ui.tappedState.value = null
            val size = snapshotFlow { map.mapState.viewport?.size }.filterNotNull().first()
            context.offline.areaShown()
            val openTrack = trackOpen
            val padding =
                if (openTrack != null) {
                    trackFitPadding(
                        size,
                        trackCardCover(
                            openTrack.openedAt,
                            snapshotFlow { CardLaidOut(ui.trackCardPlacedForState.longValue, ui.cardCoverState.value) },
                        ),
                    )
                } else {
                    areaFitPadding(size)
                }
            map.moves.toFit(
                BoundingBox(west = area.west, south = area.south, east = area.east, north = area.north),
                CameraFit(fitPadding = padding),
            )
        }
    }
    SideEffect { ui.pickingAreaState.value = areaPicker != null || foraging.pickingFind }
    // An update offered on the map: the chip's swipe puts it away until the app starts again.
    var updateDismissed by rememberSaveable { mutableLongStateOf(0L) }
    val update =
        updateNotice(
            context.updates.prompt,
            dismissedVersion = updateDismissed,
            onShown = context.updates.onPromptShown,
            onInstall = context.updates.onInstall,
            onDismiss = { updateDismissed = it },
        )
    // Guidance follows the user and a picker or planned along-route search has the map: neither leaves the map to a track.
    val mapTaken = guidance != null || areaPicker != null || foraging.pickingFind || plannedAlongSearch != null
    TrackFitEffect(
        track = context.tracks.track,
        mapTaken = mapTaken,
        linkedPlaceGeneration = linkedPlace.generation,
        closeSearch = { search?.controller?.close() },
        closeLinkedPlace = links.onClosePlace,
        clearTapped = {
            clearDepartureRunNavigation(ui, places?.departures)
            ui.tappedState.value = null
        },
        cardLaidOut = { CardLaidOut(ui.trackCardPlacedForState.longValue, ui.cardCoverState.value) },
        fitTrack = { opened, cover ->
            map.moves.toFit(
                trackBounds(opened.track),
                CameraFit(fitPadding = trackFitPadding(map.mapState.viewport?.size, cover)),
            )
        },
    )
    val hasPlacePage =
        placePage != null ||
            selected != null ||
            ui.browsingDepartureStopState.value != null ||
            session.linkOpening ||
            session.linkedShownPlace != null
    val collectionSlot =
        rememberCollectionMapUi(
            config = writes.collectionMap,
            own = map.own,
            shown = map.collectionData,
            findOverturePlace = places?.findOverturePlace,
            searchOpen = session.searchOpen,
            linkedPlaceOpening = session.linkOpening || session.linkedShownPlace != null,
            linkedPlaceGeneration = linkedPlace.generation,
            latestLinkedPlaceGeneration = { currentLinkedPlace.generation },
            trackOpenedAt = context.tracks.track?.openedAt,
            mapTaken = mapTaken,
            hasPlacePage = hasPlacePage,
            onPrepareFit = {
                clearDepartureRunNavigation(ui, places?.departures)
                links.onClosePlace()
                ui.tappedState.value = null
                foraging.closeSheets()
            },
            openTapped = session.openTapped,
            openLinkedPlace = links.onOpenPlace,
            showLinkedPlace = links.onShowPlace,
            onPinSelect = { handler -> map.onCollectionPinSelect.value = handler },
            mapState = map.mapState,
            moves = map.moves,
            latestRoomTop = {
                ui.uncoveredMapState.value
                    ?.takeIf { shown == null && it.first == map.collectionData?.mapKey }
                    ?.second
                    ?.top ?: 0.dp
            },
            linkedGenerationState = ui.collectionLinkedGenState,
        )
    val trackSlot =
        rememberOpenTrackUi(
            track = context.tracks.track,
            onCloseTrack = context.tracks.onClose,
            onShareTrack = context.tracks.onShare,
            trackSaved = context.tracks.saved,
            onSaveTrack = context.tracks.onSave,
            onStartTrack = session.mapDirections.startTrackGuidance,
            onSelectTrackMode = context.tracks.onSelectMode,
            onReverseTrack = context.tracks.onReverse,
            placeOpen = hasPlacePage,
            searchOpen = session.searchOpen,
            mapTaken = mapTaken,
            hasPlacePage = placePage != null,
            trackMark = ui.trackMarkState.value,
            onTrackMarkChange = { ui.trackMarkState.value = it },
            onCardPlacedFor = { ui.trackCardPlacedForState.longValue = it },
            cardCover = { ui.cardCoverState.value },
            startDirections = startDirections,
            openTapped = session.openTapped,
            mapState = map.mapState,
            moves = map.moves,
        )

    val overpassTransitCollections =
        map.detailLayers.transitOverpassCollections.value
            ?.takeUnless { it.isEmpty }
    val transitLineOn =
        MapDetail.Transit in map.layerChoice.shownDetails &&
            (map.transitVectorActive || overpassTransitCollections != null)
    val linkedPlaceOpen = session.linkOpening || session.linkedShownPlace != null
    val searchCardOpen = selected != null
    LaunchedEffect(
        transitLineOn,
        session.searchOpen,
        searchCardOpen,
        linkedPlaceOpen,
        mapTaken,
        context.tracks.track != null,
        map.collectionData != null,
        session.directionsState != null,
    ) {
        if (!transitLineOn ||
            session.searchOpen ||
            searchCardOpen ||
            linkedPlaceOpen ||
            mapTaken ||
            context.tracks.track != null ||
            map.collectionData != null ||
            session.directionsState != null
        ) {
            ui.tappedTransitRouteState.value = null
            ui.tappedTransitRouteDetailsState.value = null
            ui.focusedTransitVectorStopState.value = null
            ui.transitRouteSheetStopState.value = null
        }
    }
    val onRetryRouteStops =
        rememberTappedTransitRouteRetry(
            tappedRoute = ui.tappedTransitRouteState.value,
            mapState = map.mapState,
            transitVectorActive = map.transitVectorActive,
            transitOn = MapDetail.Transit in map.layerChoice.shownDetails,
            transitReloadToken = map.transitReloadToken,
            restKey = map.restState.value,
            transitVectorDrawn = ui.transitVectorDrawnState.value,
            overpassTransitCollections = overpassTransitCollections,
            transitOverpassLayer = places?.transitOverpass,
            restViewBox =
                map.restState.value
                    ?.view
                    ?.let { viewBox(it.west, it.south, it.east, it.north) },
            overpassServers = map.detailLayers.overpassServers,
            online = map.layerChoice.usable,
            detailsState = ui.tappedTransitRouteDetailsState,
        )
    SideEffect {
        map.onTransitStopSelect.value = { stop ->
            session.openTapped(stop.toPlaceRef())
        }
    }
    SystemBack(enabled = ui.tappedTransitRouteState.value != null && !hasPlacePage) {
        ui.tappedTransitRouteState.value = null
        ui.tappedTransitRouteDetailsState.value = null
        ui.focusedTransitVectorStopState.value = null
        ui.transitRouteSheetStopState.value = null
    }
    val transitRouteSlot =
        ui.tappedTransitRouteState.value?.let { tappedRoute ->
            transitVectorRouteSlot(
                route = tappedRoute,
                details = ui.tappedTransitRouteDetailsState.value,
                focusedStop = ui.focusedTransitVectorStopState.value,
                onSelectCorridorRoute = { entry ->
                    ui.focusedTransitVectorStopState.value = null
                    if (entry.relId != tappedRoute.relId) {
                        ui.tappedTransitRouteDetailsState.value = null
                    }
                    ui.tappedTransitRouteState.value = tappedRoute.selectCorridorRoute(entry)
                },
                onFocusStop = { stop ->
                    ui.focusedTransitVectorStopState.value = stop.point
                },
                onSelectStop = { stop ->
                    ui.focusedTransitVectorStopState.value = stop.point
                    clearDepartureRunNavigation(ui, places?.departures)
                    search?.controller?.close()
                    links.onClosePlace()
                    ui.tappedState.value = stop.toPlaceRef()
                },
                onOpenOsmRelation = { relId -> openLink("https://www.openstreetmap.org/relation/$relId") },
                onRetryStops = onRetryRouteStops,
                onClose = {
                    ui.tappedTransitRouteState.value = null
                    ui.tappedTransitRouteDetailsState.value = null
                    ui.focusedTransitVectorStopState.value = null
                    ui.transitRouteSheetStopState.value = null
                },
                stop = ui.transitRouteSheetStopState.value ?: SheetStop.Half,
                onStopChange = { ui.transitRouteSheetStopState.value = it },
            )
        }

    val searchPinsActive =
        session.searchState?.let { it.results.isNotEmpty() || it.selected != null || it.categoryOnMap != null } == true
    val activeOpenPage = currentOpenPage?.takeIf { it.place.uri == shown?.place?.uri }
    val suppressedFuelUris =
        buildSet {
            shown?.place?.uri?.let(::add)
            activeOpenPage?.fuelPrices?.let { add(fuelStationUri(it.station.country, it.station.id)) }
        }
    MapFuelOverlayEffect(
        mapState = map.mapState,
        fuelPrices = places?.fuelPrices,
        servers = servers,
        offlineMode = regions.offlineMode,
        layerHeld = map.layerHeld,
        suppressed =
            ui.alongRouteOpenState.value ||
                map.collectionData != null ||
                ui.pickingArea ||
                searchPinsActive ||
                activeTheme != null,
        suppressedUris = suppressedFuelUris,
        suppressedPoint = shown?.place?.point ?: activeOpenPage?.card?.point,
        overlayState = ui.mapFuelOverlayState,
    )
    val satellite = rememberSatelliteImageryState(map.mapState, servers, map.detailLayers.typeTiles.value, map.satelliteWindow)
    val mapCredits =
        mapCreditsOf(
            style = (map.fallback.current ?: map.sources.first()).attribution,
            layers = map.detailLayers.creditLayers(satellite.credits) + foraging.credits + ui.mapFuelOverlayState.value.credits,
            wheelchair = map.detailLayers.wheelchairPlaces.value != null,
            openStreetMap = map.detailLayers.creditOsm || foraging.forestsState.value != null,
        )
    // A download from the chip that does not fit says so here, as on Offline maps.
    regions.regions?.let { RegionMessages(it.messages, map.snackbarHostState) }
    val regionsUi =
        regions.regions?.let {
            mapRegionsUi(
                it,
                map.mapState,
                map.restState.value,
                { at -> map.restState.value = at },
                map.areas,
                regions.offlineMode,
                map.connected,
                regions.wifiOnly,
                regions.onOfflineModeChange,
                regions.onOpenOfflineMaps,
            )
        }
    LaunchedEffect(context.tracks.track, map.collectionData) {
        if (context.tracks.track != null || map.collectionData != null) {
            ui.activeThemeState.value = null
        }
    }
    SystemBack(
        enabled =
            activeTheme != null &&
                !hasPlacePage &&
                !foraging.pickingFind &&
                areaPicker == null &&
                !session.guiding &&
                ui.tappedTransitRouteState.value == null &&
                map.collectionData == null &&
                context.tracks.track == null &&
                !session.searchOpen,
    ) {
        if (foraging.selectedForest != null || foraging.selectedFind != null) {
            foraging.closeSheets()
        } else {
            ui.activeThemeState.value = null
            foraging.clearSelection()
        }
    }
    val themeUi =
        if (activeTheme == MapTheme.Nature) {
            val zoomedOut =
                foraging.layerState?.zoomedOut
                    ?: !(map.mapState.cameraPosition.zoom reaches ForagingLayer.MIN_ZOOM)
            val forecastVisible = map.layerChoice.usable && !zoomedOut
            val activeForecast =
                if (!forecastVisible) {
                    null
                } else {
                    foraging.selectedForaging
                        ?: foraging.layerState?.cells?.firstOrNull { it.cell == centerCell }
                        ?: places?.foraging?.forecastOf(centerCell)
                }
            val shownCell = foraging.selectedForaging?.cell ?: centerCell
            val hasTappedSubItem = foraging.selectedForest != null || foraging.selectedFind != null
            val themeForestSummary =
                if (!forecastVisible || hasTappedSubItem) {
                    null
                } else {
                    foraging.forestSummary
                        ?: places
                            ?.foragingForests
                            ?.forestsInCell(shownCell)
                            ?.let(::summarizeForests)
                            ?.takeIf { it.total > 0 }
                }
            val themeCellFinds =
                when {
                    !forecastVisible || hasTappedSubItem -> emptyList()
                    foraging.selectedForaging != null -> foraging.cellFinds
                    else -> places?.foragingFinds?.findsInCell(shownCell).orEmpty()
                }
            val themeRegionCellLookup = (foraging.activeCell ?: centerCell).let { foraging.regions[it] }
            val clearTapped: (() -> Unit)? = if (hasTappedSubItem) foraging.closeSheets else null
            MapThemeUi(
                theme = MapTheme.Nature,
                pinned = MapTheme.Nature.pinnedDetail in context.layers.mapDetails,
                onPinnedChange = { pin -> context.layers.onMapDetailChange(MapTheme.Nature.pinnedDetail, pin) },
                onClose = {
                    ui.activeThemeState.value = null
                    foraging.clearSelection()
                },
                slot =
                    natureThemeSlot(
                        state =
                            NatureThemeUiState(
                                usable = map.layerChoice.usable,
                                offlineMode = regions.offlineMode,
                                zoomedOut = zoomedOut,
                                unreachable = foraging.anyLayerUnreachable,
                                centerLat = centerLat,
                                forecast = activeForecast,
                                forest = foraging.selectedForest,
                                forestSummary = themeForestSummary,
                                findCell = foraging.selectedFind,
                                cellFinds = themeCellFinds,
                                findsUnreachable = foraging.findsUnreachable,
                                region = themeRegionCellLookup,
                                mushroomPickingBans = context.mushroomPickingBans,
                                credits = servers[Service.OpenMeteo].flatMap { it.attribution }.distinct(),
                                onZoomIn = {
                                    val targetZoom = maxOf(map.mapState.cameraPosition.zoom, ForagingLayer.MIN_ZOOM + 0.1)
                                    map.scope.launch {
                                        map.moves.step(CameraUpdate(center = map.mapState.cameraPosition.center, zoom = targetZoom))
                                    }
                                },
                                onRetry = foraging.retryAll,
                                onRetryFinds = foraging.retryFinds,
                                onShareFind = {
                                    foraging.startSharePicker(
                                        map.locationState.lastLocation?.position,
                                        map.mapState.cameraPosition.center,
                                        map.mapState.cameraPosition.zoom,
                                    ) { target, zoom ->
                                        map.scope.launch { map.moves.toPlace(target, zoom = zoom) }
                                    }
                                },
                                onOpenForestPlace = { ref ->
                                    foraging.closeSheets()
                                    session.openTapped(ref)
                                },
                                onOpenMushroomPickingBans = context.onOpenMushroomPickingBans,
                                onClearTappedItem = clearTapped,
                            ),
                        stop = ui.themeSheetStopState.value,
                        onStopChange = { ui.themeSheetStopState.value = it },
                    ),
            )
        } else {
            null
        }
    val slots =
        MapRouteScreenSlots(
            placePage = placePage,
            guidance = guidance,
            plannedAlongSearch = plannedAlongSearch,
            startSearch = startSearch,
            areaPicker = areaPicker,
            pickedForagingCell = pickedForagingCell,
            update = update,
            collectionSlot = collectionSlot,
            trackSlot = trackSlot,
            transitRouteSlot = transitRouteSlot,
            themeUi = themeUi,
            satellite = satellite,
            mapCredits = mapCredits,
            regionsUi = regionsUi,
        )
    MapRouteScreen(context = context, ui = ui, map = map, session = session, slots = slots)
}

/**
 * Fits each newly opened GPX track once above its laid-out card, closing search, any linked place,
 * and any tapped place. Defers while guidance or a picker takes the map ([mapTaken]), and drops the
 * deferred fit if an external link opens ([linkedPlaceGeneration] advances) before the map is free.
 */
@Composable
fun TrackFitEffect(
    track: OpenTrack?,
    mapTaken: Boolean,
    linkedPlaceGeneration: Int,
    closeSearch: () -> Unit,
    closeLinkedPlace: () -> Unit,
    clearTapped: () -> Unit,
    cardLaidOut: () -> CardLaidOut,
    fitTrack: suspend (OpenTrack, Dp?) -> Unit,
) {
    // A track opened from a file: the map fits it once per opening, above its card, and search and the
    // open place (tapped, picked or a link's) close so the card shows. Saved, as for a link's place, so
    // returning from Settings or recreating the activity keeps where the user has moved the map since.
    // The fit waits (a frame or two) for this opening's card to be laid out, so it fits above the card
    // as tall as it is at the phone's font size; a card that does not show in time gets the fit for one
    // at the usual size. While guidance or the area picker has the map, all of it waits for the map to
    // be free (trackFit): closing the place guidance leads to would end the guidance.
    var trackFittedAt by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(track?.openedAt, track?.fitOnOpen, mapTaken) {
        val fit = trackFit(track?.openedAt, trackFittedAt, mapTaken)
        if (track != null && !track.fitOnOpen) {
            trackFittedAt = track.openedAt
            return@LaunchedEffect
        }
        trackFittedAt = fit.fittedAt
        val opened = track?.takeIf { fit.now } ?: return@LaunchedEffect
        closeSearch()
        closeLinkedPlace()
        clearTapped()
        // Counted as fitted already: a rotation in these frames leaves the map where it is, as a pick's
        // move cut short does.
        val cover = trackCardCover(opened.openedAt, snapshotFlow(cardLaidOut))
        fitTrack(opened, cover)
    }
    // A link from another app opened while the fit waits takes the map instead (fittedAtAfterOpening):
    // it would end guidance, and the waiting fit would then close it again. Each open, show or close of
    // a link's place grows the generation.
    var openingsSeen by remember { mutableStateOf(linkedPlaceGeneration) }
    LaunchedEffect(linkedPlaceGeneration) {
        if (linkedPlaceGeneration == openingsSeen) return@LaunchedEffect
        openingsSeen = linkedPlaceGeneration
        // Runs in the same composition where `shown` changes, while `mapTaken` is still true in this
        // frame: `directions.close()` (above) updates `directionsState` for the next composition, so
        // `trackFittedAt` is marked before the fit effect above sees `mapTaken = false`.
        trackFittedAt = fittedAtAfterOpening(track?.openedAt, trackFittedAt, mapTaken)
    }
}

/** Draws [MapScreen] and the live [MaplibreMap] canvas with tap and long-click callbacks. */
@Composable
private fun MapRouteScreen(
    context: MapRouteOverlaysContext,
    ui: MapRouteUiState,
    map: MapRouteMapState,
    session: MapRouteSessionState,
    slots: MapRouteScreenSlots,
) {
    val openStreetView by rememberUpdatedState(context.onOpenStreetView)
    // Updated for the MapInteractions callback, which is remembered across recompositions.
    val currentMap by rememberUpdatedState(map)
    val currentSession by rememberUpdatedState(session)
    val currentShown by rememberUpdatedState(session.shown)
    val currentRouteUri by rememberUpdatedState(session.directionsState?.placeUri)
    val currentEmissionZoneDetails by rememberUpdatedState(map.emissionZoneMapData.detailsById)
    val haptics = LocalHapticFeedback.current
    val foraging = map.foraging
    val servers = context.servers
    val foundRoute = session.foundRoute
    val foundTransit = session.foundTransit
    val mapState = map.mapState
    val places = context.places
    val layerStatusPresentation = rememberLayerStatusPresentation(ui = ui, map = map)
    // Add a spot belongs to the Overnight view: its pin goes when the button does (a new search, Back, a route,
    // guidance), so the map's taps are never left blocked under no pin.
    val spotOffered = addSpotOffered(session.searchState, places != null, session.guiding)
    LaunchedEffect(spotOffered) { if (!spotOffered) ui.pickingSpotState.value = false }
    MapScreen(
        addSpot =
            if (spotOffered) {
                AddSpotUi(
                    picking = ui.pickingSpotState.value,
                    onStart = { ui.pickingSpotState.value = true },
                    onBack = { ui.pickingSpotState.value = false },
                    onPick = { at ->
                        // Null only while the map cannot yet convert screen points: the pin stays for another tap.
                        mapState.positionFromScreenLocation(at)?.let { point ->
                            // First, before the page opens: openTapped opens nothing while the map's taps are
                            // blocked, and a page that opens during the pick ends it as Back would.
                            ui.pickingSpotState.value = false
                            // The point's own page, as a long-press drops it: Slept here and Add a missing place are there.
                            // It opens over the Overnight view, as a result's page, so closing it brings the view back;
                            // at the zoom the user chose, with the pin moved into the map the page leaves.
                            val spot = droppedPin(point.latitude, point.longitude).copy(zoom = mapState.cameraPosition.zoom)
                            // selectSpot refuses only when the view left between this composition and the tap:
                            // the point's page then opens on its own, as a long-press opens it.
                            if (context.search?.controller?.selectSpot(spot) != true) session.openTapped(spot)
                        }
                    },
                )
            } else {
                null
            },
        regions = slots.regionsUi,
        attribution = slots.mapCredits,
        mapUnavailable = map.styleRetry.unavailable,
        onRetryMap = map.styleRetry::retryNow,
        onMyLocation = map.myLocation,
        onOpenYou = context.onOpenYou,
        you = context.you,
        updateReady = context.updates.ready,
        missing = context.health.missing,
        onTryAgain = context.health.onTryAgain,
        retrying = context.health.retrying,
        busyServices = context.health.busy,
        pinakesFallback = map.layerState?.fallback,
        foragingCell = foraging.selectedForaging,
        foragingForest = foraging.selectedForest,
        foragingForestSummary = foraging.forestSummary,
        foragingFind = foraging.selectedFind,
        foragingCellFinds = foraging.cellFinds,
        foragingFindsUnreachable = foraging.findsUnreachable,
        onRetryForagingFinds = foraging.retryFinds,
        onShareForagingFind = {
            foraging.startSharePicker(
                map.locationState.lastLocation?.position,
                mapState.cameraPosition.center,
                mapState.cameraPosition.zoom,
            ) { target, zoom ->
                map.scope.launch { map.moves.toPlace(target, zoom = zoom) }
            }
        },
        foragingPicker =
            slots.pickedForagingCell?.let { cell ->
                ForagingGridPickerUi(
                    cell = cell,
                    region = foraging.regions[cell.parentCell],
                    mushroomPickingBans = context.mushroomPickingBans,
                    onShareHere = {
                        foraging.finishPicker()
                        session.openMapPlace(cell.toPlaceRef())
                    },
                    onCancel = foraging.cancelPicker,
                )
            },
        onOpenForagingPlace = { ref ->
            foraging.closeSheets()
            session.openTapped(ref)
        },
        foragingRegion = foraging.activeCell?.let { foraging.regions[it] },
        mushroomPickingBans = context.mushroomPickingBans,
        onOpenMushroomPickingBans = context.onOpenMushroomPickingBans,
        foragingCredits = servers[Service.OpenMeteo].flatMap { it.attribution }.distinct(),
        onCloseForagingCell = foraging.closeSheets,
        emissionZone = ui.selectedEmissionZoneState.value,
        onCloseEmissionZone = { ui.selectedEmissionZoneState.value = null },
        imageryNote = NO_SHARPER_IMAGERY_TEXT.takeIf { slots.satellite.noSharperImagery },
        update = slots.update,
        snackbarHostState = map.snackbarHostState,
        search = session.mapSearch,
        placePage = slots.placePage,
        areaPicker = slots.areaPicker,
        onUncoveredMap = { room ->
            ui.uncoveredMapState.value =
                room?.let { r ->
                    uncoveredMapTargetKey(session.shown?.place?.uri, map.collectionData?.mapKey, session.searchOpen)?.let { it to r }
                }
        },
        onSheetAtTop = { ui.sheetAtTopState.value = it },
        onCardCover = { ui.cardCoverState.value = it },
        guidance = slots.guidance,
        plannedAlongSearch = slots.plannedAlongSearch,
        startSearch = slots.startSearch,
        routePickPrompt =
            ui.pickingMapEndState.value?.let { choice ->
                RoutePickPrompt(
                    title = "Tap a place or hold to drop a pin",
                    onBack = {
                        session.startController?.startEditing()
                        ui.choosingEndState.value = choice
                        ui.pickingMapEndState.value = null
                    },
                )
            },
        chrome = map.chrome,
        mapDataShown = ui.mapDataShown,
        mapData =
            MapDataUi(
                map = slots.mapCredits,
                search =
                    (slots.guidance?.alongRouteSearch ?: slots.plannedAlongSearch)
                        ?.takeIf { it.state.showingResults }
                        ?.state
                        ?.let { alongRouteCredits(servers, it) }
                        ?: session.searchState
                            ?.let { mapSearchCredits(servers, it) }
                            .orEmpty(),
                routing =
                    when {
                        foundRoute != null -> routeCredits(servers, foundRoute.server)
                        foundTransit != null -> transitCredits(servers, foundTransit.plan.server, foundTransit.plan.enrichedBySwiss)
                        else -> emptyList()
                    },
            ),
        controls = mapControlsUi(map.connected, map.snackbarHostState, map.scope, context.zoomButtons, map.moves, mapState),
        layers = layerStatusPresentation.layersUi,
        layerNotice =
            layerStatusPresentation.notice.takeUnless {
                ui.activeThemeState.value == MapTheme.Nature && it?.detail == MapDetail.Foraging
            },
        onTapLayerNotice = layerStatusPresentation.onTapNotice,
        onDismissLayerNotice = layerStatusPresentation.onDismissNotice,
        track = slots.trackSlot,
        collection = slots.collectionSlot,
        transitRoute = slots.transitRouteSlot,
        theme = slots.themeUi,
    ) {
        RouteMapWithDragOverlay(
            ui = ui,
            mapState = mapState,
            directions = session.directions,
            directionsState = session.directionsState,
            snackbarHostState = map.snackbarHostState,
            scope = map.scope,
            interactions =
                remember(mapState, places) {
                    MapInteractions {
                        callbacks {
                            click {
                                onUnhandled { event ->
                                    val liveMap = currentMap
                                    val liveSession = currentSession
                                    if (places != null && !mapTapBlocked(liveSession.transitGuiding, ui.mapTapsBlocked) &&
                                        !ui.alongRouteOpenState.value
                                    ) {
                                        // Only highlights whose base style source is drawn count on a tap.
                                        val highlighted = liveMap.poiTiles.drawnHighlights(liveMap.pubkyPlaces)
                                        val coverage =
                                            !liveSession.guiding &&
                                                liveMap.detailLayers.photoTiles.value != null &&
                                                ui.onMapRoutePickState.value == null
                                        val transitVectorOn =
                                            !liveSession.guiding &&
                                                ui.onMapRoutePickState.value == null &&
                                                MapDetail.Transit in liveMap.layerChoice.shownDetails &&
                                                (
                                                    liveMap.transitVectorActive ||
                                                        liveMap.detailLayers.transitOverpassCollections.value
                                                            ?.isEmpty == false
                                                )
                                        liveMap.scope.launch {
                                            // A place at the tap opens; else street view's coverage opens street view there;
                                            // a tap on neither closes an open place sheet (outside route planning) or does nothing.
                                            when (
                                                val tap =
                                                    mapTapAt(
                                                        coverage,
                                                        placeAt = { mapState.tappedAt(event.screenOffset, highlighted) },
                                                        streetAt = { mapState.streetViewAt(event.screenOffset) },
                                                        transitActive = transitVectorOn,
                                                        transitStopAt = { mapState.transitStopAt(event.screenOffset) },
                                                        transitRouteAt = { mapState.transitRouteAt(event.screenOffset) },
                                                        isNamedPlace = { !it.name.isNullOrBlank() },
                                                    )
                                            ) {
                                                is MapTap.Place -> {
                                                    liveSession.openTapped(tap.place)
                                                }

                                                is MapTap.TransitRoute -> {
                                                    ui.tappedState.value = null
                                                    ui.focusedTransitVectorStopState.value = null
                                                    if (ui.tappedTransitRouteState.value?.relId != tap.route.relId) {
                                                        ui.tappedTransitRouteDetailsState.value = null
                                                    }
                                                    ui.transitRouteSheetStopState.value = SheetStop.Half
                                                    ui.tappedTransitRouteState.value = tap.route
                                                }

                                                is MapTap.Street -> {
                                                    openStreetView(tap.start)
                                                }

                                                MapTap.Empty -> {
                                                    if (liveSession.guiding) {
                                                        ui.guidedTappedPlaceState.value = null
                                                    } else {
                                                        val mapPick = ui.onMapRoutePickState.value
                                                        val at = event.position
                                                        if (mapPick != null && at != null) {
                                                            mapPick(droppedPin(at.latitude, at.longitude))
                                                        } else {
                                                            val open = currentShown
                                                            if (open != null) {
                                                                closeOnEmptyMapTap(
                                                                    placeOpen = true,
                                                                    routeOpen = open.place.uri == currentRouteUri,
                                                                    closePlace = open.onClose,
                                                                )
                                                            } else if (ui.tappedTransitRouteState.value != null) {
                                                                ui.tappedTransitRouteState.value = null
                                                                ui.tappedTransitRouteDetailsState.value = null
                                                                ui.focusedTransitVectorStopState.value = null
                                                                ui.transitRouteSheetStopState.value = null
                                                            } else if (currentEmissionZoneDetails.isNotEmpty()) {
                                                                mapState
                                                                    .emissionZoneAt(
                                                                        event.screenOffset,
                                                                        currentEmissionZoneDetails,
                                                                    )?.let { zone ->
                                                                        ui.selectedEmissionZoneState.value = zone
                                                                    }
                                                            }
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                    ClickResult.Pass
                                }
                            }
                            // Anywhere, also on a point of interest: the point itself, as in Google Maps.
                            longClick {
                                onEvent { event ->
                                    // No position while the map cannot yet convert screen points.
                                    val at = event.position
                                    val liveSession = currentSession
                                    val liveDir = liveSession.directionsState
                                    val liveRoute = (liveDir?.status as? RouteStatus.Found)?.route
                                    val routeHit =
                                        !liveSession.guiding &&
                                            ui.onMapRoutePickState.value == null &&
                                            liveDir != null &&
                                            liveDir.mode != TravelMode.Transit &&
                                            liveRoute != null &&
                                            mapState.hitTestRouteAtDp(
                                                event.screenOffset,
                                                liveRoute.points,
                                                liveDir.throughPoints,
                                            ) != null
                                    if (places == null || mapTapBlocked(liveSession.transitGuiding, ui.mapTapsBlocked) ||
                                        ui.alongRouteOpenState.value ||
                                        ui.routeDragActiveState.value != null ||
                                        routeHit ||
                                        at == null
                                    ) {
                                        return@onEvent ClickResult.Pass
                                    }
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    liveSession.openTapped(droppedPin(at.latitude, at.longitude))
                                    ClickResult.Consume
                                }
                            }
                        }
                    }
                },
        )
    }
}

/** Layer-panel statuses, active map notice, and stable callbacks produced by [rememberLayerStatusPresentation]. */
class LayerStatusPresentation(
    val layersUi: MapLayersUi?,
    val notice: MapNotice.LayerStatus?,
    val onTapNotice: (MapNotice.LayerStatus) -> Unit,
    val onDismissNotice: (MapNotice.LayerStatus) -> Unit,
)

/** Updates only the narrow along-route open/pin states when open or pin data actually changed. */
fun publishAlongRouteState(
    ui: MapRouteUiState,
    searchUi: GuidanceSearchUi?,
) {
    val nextOpen = searchUi?.state?.open == true
    if (ui.alongRouteOpenState.value != nextOpen) {
        ui.alongRouteOpenState.value = nextOpen
    }
    val nextPins =
        searchUi
            ?.takeIf { it.state.showingResults }
            ?.let { AlongRoutePinsState(it.state, it.onSelectPlace) }
    if (ui.alongRoutePinsState.value != nextPins) {
        ui.alongRoutePinsState.value = nextPins
    }
}

/** Memoizes mapped saved-place pins so camera frame moves do not re-filter [OwnData.saved]. */
@Composable
fun rememberSavedPins(
    own: OwnData?,
    mapPins: (List<SavedEntry>) -> List<SavedEntry> = ::savedPins,
): List<SavedEntry> = remember(own?.saved) { own?.let { mapPins(it.saved) }.orEmpty() }

@Composable
private fun rememberLayerStatusPresentation(
    ui: MapRouteUiState,
    map: MapRouteMapState,
): LayerStatusPresentation {
    val mapState = map.mapState
    val latestMap by rememberUpdatedState(map)
    val latestSavedPins by rememberUpdatedState(rememberSavedPins(map.own))
    val restingView = remember(mapState) { mutableStateOf<GeoBox?>(null) }
    LaunchedEffect(mapState) {
        var instant = !mapState.isCameraMoving
        snapshotFlow { if (mapState.isCameraMoving) null else mapState.viewport?.visibleBounds }
            .collectLatest { bounds ->
                if (bounds == null) return@collectLatest
                if (instant) {
                    instant = false
                } else {
                    delay(CAMERA_REST_MS)
                    yield()
                }
                restingView.value = viewBox(bounds.west, bounds.south, bounds.east, bounds.north)
            }
    }

    val styleUrl = map.fallback.current?.url
    val outdoorOn = MapDetail.Outdoor in map.layerChoice.shownDetails
    val poiBase = map.poiTiles.base
    LaunchedEffect(mapState, outdoorOn, poiBase, styleUrl) {
        observeRenderedLayerDrawn(
            mapState = mapState,
            active = outdoorOn && poiBase != null,
            minZoom = OUTDOOR_MIN_ZOOM,
            layerPrefix = OUTDOOR_LAYER_PREFIX,
            targetState = ui.outdoorDrawnState,
        )
    }

    val photoTiles = map.detailLayers.photoTiles.value
    LaunchedEffect(mapState, photoTiles, poiBase, styleUrl) {
        if (photoTiles == null) ui.streetPhotosDrawnState.value = null
        observeRenderedLayerDrawn(
            mapState = mapState,
            active = photoTiles != null,
            minZoom = STREET_PHOTO_GRID_ZOOM.toDouble(),
            layerPrefix = STREET_PHOTOS_LAYER_PREFIX,
            targetState = ui.streetPhotosDrawnState,
        )
    }

    val transitVectorOn = map.transitVectorActive && MapDetail.Transit in map.layerChoice.shownDetails
    LaunchedEffect(mapState, transitVectorOn, styleUrl) {
        if (!transitVectorOn) ui.transitVectorDrawnState.value = null
        observeRenderedLayerDrawn(
            mapState = mapState,
            active = transitVectorOn,
            minZoom = RegionMapFiles.TRANSIT_MIN_ZOOM.toDouble(),
            layerPrefix = TRANSIT_VECTOR_PREFIX,
            targetState = ui.transitVectorDrawnState,
            wholeMinZoom = true,
        )
    }

    val transitViewMemo = remember(mapState) { TransitOverpassViewMemo() }
    val emissionZonesViewMemo = remember(mapState) { EmissionZonesViewMemo() }
    return rememberLayerStatusPresentation(
        activeDetailState = ui.lastSwitchedOnDetailState,
        baseLayersUi = map.detailLayers.layersUi,
        cameraZoom = { mapState.cameraPosition.zoom },
        restingView = {
            restingView.value ?: latestMap.restState.value
                ?.view
                ?.let { v -> viewBox(v.west, v.south, v.east, v.north) }
        },
        signalsOf = { zoom, view ->
            val currentMap = latestMap
            val transitOverpassState = currentMap.detailLayers.transitOverpassState.value
            val transitOverpassCells = transitOverpassState?.takeIf { !it.zoomedOut }?.places.orEmpty()
            val emissionZonesData = currentMap.detailLayers.emissionZoneMapDataState.value
            val emissionZonesCheck =
                if (currentMap.detailLayers.emissionZonesLoaded && currentMap.detailLayers.emissionZones.isNotEmpty()) {
                    if (!emissionZonesData.ready) {
                        EmissionZonesViewCheck(ready = false, drawsInView = false)
                    } else {
                        emissionZonesViewMemo.get(emissionZonesData.activeZones, view)
                    }
                } else {
                    null
                }
            MapDetailStatusSignals(
                choice = currentMap.layerChoice,
                zoom = zoom,
                view = view,
                tileStates = currentMap.detailLayers.tileStates.value,
                tileServers = currentMap.detailLayers.tileServers,
                pubkyPlaces = currentMap.layerState,
                ownLoaded = !currentMap.hasWriteController || currentMap.own != null,
                savedPins = latestSavedPins,
                streetPhotos = currentMap.detailLayers.photoLayerState.value ?: StreetPhotoLayerState.Off,
                streetPhotosDrawn = ui.streetPhotosDrawnState.value,
                bitcoin = currentMap.detailLayers.bitcoinState.value ?: BitcoinLayerState.Off,
                poiBaseReady = currentMap.poiTiles.base != null,
                outdoorDrawn = ui.outdoorDrawnState.value,
                wheelchair = currentMap.detailLayers.wheelchairState.value,
                vegan = currentMap.detailLayers.veganState.value,
                motorhomes = currentMap.detailLayers.motorhomesState.value,
                trailConditions = currentMap.detailLayers.trailConditionsState.value,
                foraging = currentMap.foraging.layerState,
                foragingForests = currentMap.foraging.forestLayerState,
                foragingFinds = currentMap.foraging.findLayerState,
                foragingUnreachable = currentMap.foraging.anyLayerUnreachable,
                transitVectorActive = currentMap.transitVectorActive,
                transitVectorDrawn = ui.transitVectorDrawnState.value,
                transitVectorRemoteFailed = currentMap.transitVectorRemoteFailed,
                customTransitServer = currentMap.detailLayers.customTransitServer,
                transitCatalogPending = currentMap.detailLayers.transitCatalogPending,
                transitOverpass = transitOverpassState,
                transitOverpassViewCheck = transitViewMemo.get(transitOverpassCells, view),
                emissionZonesLoaded = currentMap.detailLayers.emissionZonesLoaded,
                emissionZones = currentMap.detailLayers.emissionZones,
                emissionZonesViewCheck = emissionZonesCheck,
                held = currentMap.layerHeld.value,
                heldDetails = currentMap.heldDetailsPendingMove.value,
            )
        },
        onZoomTo = { minZoom ->
            val targetZoom = maxOf(mapState.cameraPosition.zoom, minZoom + LAYER_ZOOM_TARGET_EPS)
            latestMap.scope.launch {
                latestMap.moves.step(CameraUpdate(center = mapState.cameraPosition.center, zoom = targetZoom))
            }
        },
        onPanToNearest = { detail, nearest ->
            val targetZoom = detail.nearestTargetZoom(mapState.cameraPosition.zoom)
            latestMap.scope.launch {
                latestMap.moves.toPlace(Position(longitude = nearest.lon, latitude = nearest.lat), zoom = targetZoom)
            }
        },
        onRetryDetail = { detail -> latestMap.detailLayers.onRetryDetail(detail) },
    )
}

/** Derives per-layer statuses (with debounced loading) and the active switch-on notice without recomposing on camera frames. */
@Composable
fun rememberLayerStatusPresentation(
    activeDetailState: MutableState<MapDetail?>,
    baseLayersUi: MapLayersUi?,
    cameraZoom: () -> Double,
    restingView: () -> GeoBox?,
    signalsOf: (zoom: Double, view: GeoBox?) -> MapDetailStatusSignals,
    onZoomTo: (Double) -> Unit,
    onPanToNearest: (MapDetail, GeoPoint) -> Unit,
    onRetryDetail: (MapDetail) -> Unit,
    loadingDisplayDelayMs: Long = LOADING_DISPLAY_DELAY_MS,
): LayerStatusPresentation {
    val latestSignalsOf by rememberUpdatedState(signalsOf)
    val latestHasBase by rememberUpdatedState(baseLayersUi != null)
    val rawStatuses =
        remember(activeDetailState) {
            derivedStateOf {
                if (!latestHasBase) {
                    emptyMap()
                } else {
                    detailStatusesOf(latestSignalsOf(cameraZoom(), restingView()))
                }
            }
        }
    val shownLoading = remember(activeDetailState) { mutableStateOf<Set<MapDetail>>(emptySet()) }
    LaunchedEffect(rawStatuses, loadingDisplayDelayMs) {
        val pendingJobs = HashMap<MapDetail, Job>()
        snapshotFlow { rawStatuses.value.filterValues { it == MapDetailStatus.Loading }.keys }
            .collect { currentLoading ->
                val iterator = pendingJobs.entries.iterator()
                while (iterator.hasNext()) {
                    val (detail, job) = iterator.next()
                    if (detail !in currentLoading) {
                        job.cancel()
                        iterator.remove()
                    }
                }
                if (shownLoading.value.any { it !in currentLoading }) {
                    shownLoading.value = shownLoading.value intersect currentLoading
                }
                for (detail in currentLoading) {
                    if (detail !in pendingJobs && detail !in shownLoading.value) {
                        pendingJobs[detail] =
                            launch {
                                delay(loadingDisplayDelayMs)
                                shownLoading.value = shownLoading.value + detail
                            }
                    }
                }
            }
    }
    LaunchedEffect(activeDetailState, rawStatuses) {
        var observedOnFor: MapDetail? = null
        snapshotFlow {
            val active = activeDetailState.value ?: return@snapshotFlow null
            val details = latestSignalsOf(cameraZoom(), restingView()).choice.details
            Triple(active, active in details, rawStatuses.value[active] == MapDetailStatus.Drawn)
        }.collect { entry ->
            if (entry == null) {
                observedOnFor = null
                return@collect
            }
            val (active, inDetails, drawn) = entry
            if (inDetails) observedOnFor = active
            if (drawn || (!inDetails && observedOnFor == active)) {
                activeDetailState.value = null
                observedOnFor = null
            }
        }
    }
    val statusesState =
        remember(rawStatuses, shownLoading) {
            derivedStateOf {
                val loadingShown = shownLoading.value
                rawStatuses.value
                    .mapNotNull { (detail, status) ->
                        if (status == MapDetailStatus.Loading && detail !in loadingShown) {
                            null
                        } else {
                            detail to status
                        }
                    }.toMap()
            }
        }
    val noticeState =
        remember(activeDetailState, statusesState) {
            derivedStateOf { layerNoticeOf(activeDetailState.value, statusesState.value) }
        }
    val latestBaseOnDetailChange by rememberUpdatedState(baseLayersUi?.onDetailChange)
    val latestOnZoomTo by rememberUpdatedState(onZoomTo)
    val latestOnPanToNearest by rememberUpdatedState(onPanToNearest)
    val latestOnRetryDetail by rememberUpdatedState(onRetryDetail)
    val onDetailChange =
        remember(activeDetailState) {
            { detail: MapDetail, on: Boolean ->
                if (on) {
                    activeDetailState.value = detail
                } else if (activeDetailState.value == detail) {
                    activeDetailState.value = null
                }
                latestBaseOnDetailChange?.invoke(detail, on)
                Unit
            }
        }
    val onTapNotice =
        remember {
            { notice: MapNotice.LayerStatus ->
                when (val status = notice.status) {
                    is MapDetailStatus.TooFarOut -> {
                        latestOnZoomTo(status.minZoom)
                    }

                    is MapDetailStatus.Empty -> {
                        status.nearest?.let { latestOnPanToNearest(notice.detail, it) }
                    }

                    MapDetailStatus.Unreachable -> {
                        latestOnRetryDetail(notice.detail)
                    }

                    MapDetailStatus.Drawn, MapDetailStatus.Offline, MapDetailStatus.Loading, MapDetailStatus.NeedsConnection -> {}
                }
                Unit
            }
        }
    val onDismissNotice =
        remember(activeDetailState) {
            { _: MapNotice.LayerStatus -> activeDetailState.value = null }
        }
    val statuses = statusesState.value
    val shownNotice = noticeState.value
    val layersUi =
        remember(baseLayersUi, statuses, onDetailChange) {
            baseLayersUi?.copy(
                statuses = statuses,
                unreachable =
                    (baseLayersUi.unreachable + statuses.filterValues { it == MapDetailStatus.Unreachable }.keys.map { it.reachName })
                        .distinct(),
                onDetailChange = onDetailChange,
            )
        }
    return remember(layersUi, shownNotice, onTapNotice, onDismissNotice) {
        LayerStatusPresentation(
            layersUi = layersUi,
            notice = shownNotice,
            onTapNotice = onTapNotice,
            onDismissNotice = onDismissNotice,
        )
    }
}

internal enum class RenderedWatchEvent {
    Frame,
    Idle,
}

internal sealed interface RenderedWatchCamera {
    data object TooFarOut : RenderedWatchCamera

    data object Moving : RenderedWatchCamera

    data class Rest(
        val zoom: Double,
        val boundsKey: Any?,
    ) : RenderedWatchCamera
}

internal fun renderedWatchCamera(
    zoom: Double,
    isCameraMoving: Boolean,
    boundsKey: Any?,
    minZoom: Double,
    wholeMinZoom: Boolean = false,
): RenderedWatchCamera {
    val reached = if (wholeMinZoom) reachesSourceMinZoom(zoom, minZoom) else zoom reaches minZoom
    return when {
        !reached -> {
            RenderedWatchCamera.TooFarOut
        }

        isCameraMoving -> {
            RenderedWatchCamera.Moving
        }

        else -> {
            RenderedWatchCamera.Rest(zoom = zoom, boundsKey = boundsKey)
        }
    }
}

private suspend fun observeRenderedLayerDrawn(
    mapState: MapState,
    active: Boolean,
    minZoom: Double,
    layerPrefix: String,
    targetState: MutableState<Boolean?>,
    wholeMinZoom: Boolean = false,
) {
    observeRenderedLayerDrawn(
        events =
            mapState.events.mapNotNull { event ->
                when {
                    event is MapEvent.FrameRendered -> RenderedWatchEvent.Frame
                    event == MapEvent.Idle -> RenderedWatchEvent.Idle
                    else -> null
                }
            },
        active = active,
        cameraState = {
            val b = mapState.viewport?.visibleBounds
            renderedWatchCamera(
                zoom = mapState.cameraPosition.zoom,
                isCameraMoving = mapState.isCameraMoving,
                boundsKey = b?.let { "${it.west},${it.south},${it.east},${it.north}" },
                minZoom = minZoom,
                wholeMinZoom = wholeMinZoom,
            )
        },
        hasStyleLayer = { hasStyleLayer(mapState, layerPrefix) },
        queryDrawn = { mapState.hasRenderedLayerFeatures(layerPrefix) },
        targetState = targetState,
    )
}

internal suspend fun observeRenderedLayerDrawn(
    events: Flow<RenderedWatchEvent>,
    active: Boolean,
    cameraState: () -> RenderedWatchCamera,
    hasStyleLayer: () -> Boolean,
    queryDrawn: suspend () -> Boolean?,
    targetState: MutableState<Boolean?>,
    idleFallbackMs: Long = OUTDOOR_IDLE_FALLBACK_MS,
    postFallbackQueryIntervalMs: Long = RENDERED_QUERY_INTERVAL_MS,
    emptySettleMs: Long = RENDERED_EMPTY_SETTLE_MS,
) {
    if (!active) {
        targetState.value = null
        return
    }
    snapshotFlow(cameraState)
        .collectLatest { cam ->
            when (cam) {
                RenderedWatchCamera.TooFarOut -> {
                    targetState.value = null
                    return@collectLatest
                }

                RenderedWatchCamera.Moving -> {
                    return@collectLatest
                }

                is RenderedWatchCamera.Rest -> {}
            }
            if (!hasStyleLayer()) {
                events.first { hasStyleLayer() }
            }
            coroutineScope {
                var settled = false
                var fallbackReached = false
                var inCooldown = false
                var pendingTrailing = false
                var frameCheckInFlight = false
                val queryLock = Mutex()
                var eventsJob: Job? = null
                var fallbackJob: Job? = null
                var cooldownJob: Job? = null
                var emptyJob: Job? = null

                fun finish(result: Boolean?) {
                    if (settled) return
                    settled = true
                    targetState.value = result
                    eventsJob?.cancel()
                    fallbackJob?.cancel()
                    cooldownJob?.cancel()
                    emptyJob?.cancel()
                }

                suspend fun runCheck(finalizeIfNotDrawn: Boolean): Boolean? =
                    queryLock.withLock {
                        if (settled) return@withLock null
                        if (!hasStyleLayer()) {
                            if (finalizeIfNotDrawn) finish(false)
                            return@withLock null
                        }
                        val drawn = queryDrawn()
                        if (drawn == true) {
                            finish(true)
                        } else if (finalizeIfNotDrawn) {
                            finish(drawn ?: false)
                        }
                        drawn
                    }

                fun launchFrameCheck() {
                    if (settled || frameCheckInFlight) return
                    frameCheckInFlight = true
                    launch {
                        try {
                            runCheck(finalizeIfNotDrawn = false)
                        } finally {
                            frameCheckInFlight = false
                        }
                    }
                }

                fun scheduleCooldown() {
                    inCooldown = true
                    cooldownJob?.cancel()
                    cooldownJob =
                        launch {
                            delay(postFallbackQueryIntervalMs)
                            inCooldown = false
                            if (!settled && pendingTrailing) {
                                pendingTrailing = false
                                scheduleCooldown()
                                launchFrameCheck()
                            }
                        }
                }

                val immediate = runCheck(finalizeIfNotDrawn = false)
                if (immediate != true && !settled) {
                    targetState.value = null
                    eventsJob =
                        launch {
                            events.collect { event ->
                                if (settled) return@collect
                                when (event) {
                                    RenderedWatchEvent.Idle -> {
                                        launch { runCheck(finalizeIfNotDrawn = true) }
                                    }

                                    RenderedWatchEvent.Frame -> {
                                        if (!fallbackReached) {
                                            launchFrameCheck()
                                        } else if (!inCooldown) {
                                            scheduleCooldown()
                                            launchFrameCheck()
                                        } else {
                                            pendingTrailing = true
                                        }
                                    }
                                }
                            }
                        }
                    fallbackJob =
                        launch {
                            delay(idleFallbackMs)
                            if (settled) return@launch
                            fallbackReached = true
                            if (!inCooldown) {
                                scheduleCooldown()
                                launchFrameCheck()
                            }
                        }
                    emptyJob =
                        launch {
                            delay(emptySettleMs)
                            if (!settled) {
                                runCheck(finalizeIfNotDrawn = true)
                            }
                        }
                }
            }
        }
}

private fun hasStyleLayer(
    mapState: MapState,
    layerPrefix: String,
): Boolean =
    runCatching { mapState.style.layers.any { it.id.startsWith(layerPrefix) } }
        .getOrDefault(false)

private suspend fun MapState.hasRenderedLayerFeatures(layerPrefix: String): Boolean? {
    val size = viewport?.size ?: return null
    return try {
        val layers =
            style.layers
                .filter { it.id.startsWith(layerPrefix) }
                .map { it.id }
                .toSet()
        if (layers.isEmpty()) return null
        queryRenderedFeatures(DpRect(DpOffset.Zero, size), layers).isNotEmpty()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Exception) {
        null
    }
}

private const val LOADING_DISPLAY_DELAY_MS = 500L
private const val OUTDOOR_IDLE_FALLBACK_MS = 600L
private const val RENDERED_QUERY_INTERVAL_MS = 1_000L

// Wait 5 s before believing an empty rendered-layer check when Idle was missed: slow mobile tile fetches finish
// within a few seconds without flashing "No … here", while missed Idle events still leave Loading reliably.
private const val RENDERED_EMPTY_SETTLE_MS = 5_000L
