package to.pubky.maps.map

import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.interaction.ClickResult
import org.maplibre.compose.interaction.MapInteractions
import org.maplibre.compose.layers.LocationIndicatorDefaults
import org.maplibre.compose.layers.LocationIndicatorLayer
import org.maplibre.compose.location.LocationMeasurement
import org.maplibre.compose.location.LocationPermission
import org.maplibre.compose.location.LocationState
import org.maplibre.compose.location.LocationTrackingStatus
import org.maplibre.compose.location.rememberDefaultLocationProvider
import org.maplibre.compose.location.rememberLocationState
import org.maplibre.compose.location.rememberSystemSettingsLauncher
import org.maplibre.compose.map.MapEvent
import org.maplibre.compose.map.MapState
import org.maplibre.compose.map.MaplibreMap
import org.maplibre.compose.map.StyleLoadState
import org.maplibre.compose.map.rememberMapState
import org.maplibre.compose.overlay.DisappearingScaleBar
import org.maplibre.compose.overlay.ScaleBarMeasure
import org.maplibre.compose.overlay.ScaleBarMeasures
import org.maplibre.compose.sources.VectorTileSourceHandle
import org.maplibre.compose.style.BaseStyle
import org.maplibre.compose.util.DpPadding
import org.maplibre.spatialk.geojson.BoundingBox
import org.maplibre.spatialk.geojson.Point
import org.maplibre.spatialk.geojson.Position
import org.maplibre.spatialk.units.extensions.inMeters
import to.pubky.maps.account.AccountUser
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapType
import to.pubky.maps.config.NO_SHARPER_IMAGERY_TEXT
import to.pubky.maps.config.SATELLITE_REGIONAL_DECLARE_MIN_ZOOM
import to.pubky.maps.config.SatelliteLayerWindow
import to.pubky.maps.config.SatelliteViewBounds
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.ServerLists
import to.pubky.maps.config.Service
import to.pubky.maps.config.fallbackSatelliteViewBox
import to.pubky.maps.config.nextSatelliteLayerWindow
import to.pubky.maps.config.satelliteCreditsOf
import to.pubky.maps.config.showNoSharperImageryNote
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
import to.pubky.maps.links.LinkStop
import to.pubky.maps.links.LinkTarget
import to.pubky.maps.links.LinkedPlaceState
import to.pubky.maps.net.OfflineMode
import to.pubky.maps.net.rememberConnected
import to.pubky.maps.offline.AreaBounds
import to.pubky.maps.offline.OfflineMaps
import to.pubky.maps.offline.fitsInOneDownload
import to.pubky.maps.offline.holds
import to.pubky.maps.offline.overlaps
import to.pubky.maps.offline.regions.RegionActions
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.offline.regions.RegionQuestionDialogs
import to.pubky.maps.offline.regions.RegionRow
import to.pubky.maps.offline.regions.RegionRowState
import to.pubky.maps.offline.regions.Regions
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.offline.regions.regionNotice
import to.pubky.maps.offline.regions.regionsStyle
import to.pubky.maps.offline.regions.rememberRegionQuestions
import to.pubky.maps.offline.wholeAreaBounds
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.place.BitcoinLayerState
import to.pubky.maps.place.BitcoinPlace
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingFindCell
import to.pubky.maps.place.ForagingFindLayer
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingForestLayer
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.ForestSummary
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.OpenInApps
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceRefSaver
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.place.PlaceWriteActions
import to.pubky.maps.place.StreetPhotoLayerState
import to.pubky.maps.place.StreetPhotoTiles
import to.pubky.maps.place.StreetViewStart
import to.pubky.maps.place.TrailWay
import to.pubky.maps.place.TransitStop
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.place.WheelchairPlace
import to.pubky.maps.place.foragingCellOf
import to.pubky.maps.place.foragingFindCellOf
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.place.geoUri
import to.pubky.maps.place.isTransitStop
import to.pubky.maps.place.stopKindOf
import to.pubky.maps.place.summarizeForests
import to.pubky.maps.place.summary
import to.pubky.maps.place.summaryPartial
import to.pubky.maps.place.title
import to.pubky.maps.routes.SavedRouteMessage
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.KeptRoute
import to.pubky.maps.routing.KeptRouteState
import to.pubky.maps.routing.LastRouteStore
import to.pubky.maps.routing.MAX_ROUTE_STOPS
import to.pubky.maps.routing.RoutePanel
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TransitMapFocus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.VoiceQueryInput
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchServices
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.search.categoryOnMap
import to.pubky.maps.search.distanceText
import to.pubky.maps.search.notListed
import to.pubky.maps.search.osmIdFromUrl
import to.pubky.maps.search.pointsToFit
import to.pubky.maps.search.rowsTellTime
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.status.ServicePart
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.TrackPanel
import to.pubky.maps.tracks.TrackSheet
import to.pubky.maps.typed.TypedPlaceUi
import to.pubky.maps.typed.TypedServices
import to.pubky.maps.typed.mergeTypedPosts
import to.pubky.maps.typed.sentViews
import to.pubky.maps.typed.typedPlaceUi
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SidePanelMinWidth
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.isAppDark
import to.pubky.maps.ui.makeRoom
import to.pubky.maps.ui.reducedMotion
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.ui.sidePanelWidth
import to.pubky.maps.update.AvailableUpdate
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PlaceComposerSheet
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteIntent
import to.pubky.maps.write.WriteMessages
import to.pubky.maps.write.WriteTarget
import to.pubky.maps.write.rememberPlaceComposerState
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.time.Clock
import kotlin.time.Duration.Companion.seconds
import to.pubky.maps.links.TravelMode as LinkTravelMode

/** Remembers the initial camera position once so Compose/R8 never aliases [startView] across a huge slot scope. */
@Composable
private fun rememberInitialCamera(startView: MapView?): CameraPosition = remember { startView?.toCameraPosition() ?: WorldCamera }

/** Where the map opens on a first start (no view stored yet): the whole world. */
private val WorldCamera = CameraPosition(center = Position(longitude = 0.0, latitude = 30.0), zoom = 1.0)

/** The zoom the map moves to when it shows the user's location. */
private const val MY_LOCATION_ZOOM = 15.0

/** The zoom a place from a link is shown at when its link has none (a street, its buildings). */
private const val PLACE_ZOOM = 16.0

/** The scale bar stays this long after the zoom stopped changing. */
private val SCALE_BAR_SHOWN = 1.5.seconds

/** What a tap on the offline icon says. */
internal const val NO_CONNECTION_TEXT = "No connection. The map shows what this phone has kept."

/** The sources of [state]'s results, for Map data: Photon/Pinakes when online, offline map credits when Photon is unreachable, plus Overture when listed. */
private fun searchCredits(
    servers: ServerLists,
    state: SearchState,
): List<AttributionLink> {
    val hasOverture = state.listed.any { it.place.source == PlaceSource.Overture }
    val hasOfflineOnly = state.offlineMaps == SourceState.Answered && state.photon != SourceState.Answered
    if (!hasOfflineOnly && !hasOverture) return servers.searchAttribution()
    return buildList {
        if (state.photon == SourceState.Answered) addAll(servers.searchAttribution())
        if (hasOfflineOnly) addAll(servers.mapAttribution())
        if (hasOverture) addAll(ServerDefaults.overtureAttribution)
    }.distinct()
}

/** The map layer id of the user's own blue location dot. */
internal const val USER_LOCATION_LAYER_ID = "user-location"

/** The zoom a tapped route step is shown at: its crossing and the streets' names, as Google Maps shows a step. */
private const val STEP_ZOOM = 17.0

/** Update offer and You-button badge state for [MapRoute]. */
@Immutable
data class MapUpdateConfig(
    val ready: Boolean = false,
    val prompt: AvailableUpdate? = null,
    val onInstall: () -> Unit = {},
    val onPromptShown: () -> Unit = {},
)

/** Missing-service health notice state and retry action for [MapRoute]. */
@Immutable
data class MapMissingServices(
    val missing: Set<ServicePart> = emptySet(),
    val onTryAgain: () -> Unit = {},
    val retrying: Set<ServicePart> = emptySet(),
)

/** Incoming map-link state and place/file sharing callbacks for [MapRoute]. */
@Stable
data class MapLinkConfig(
    val linkedPlace: LinkedPlaceState = LinkedPlaceState(),
    val onSharePlace: ((PlaceRef) -> Unit)? = null,
    val onShareFile: ((SharedFile) -> Unit)? = null,
    val onOpenPlace: ((String) -> Int)? = null,
    val onShowPlace: ((PlaceRef) -> Int)? = null,
    val onClosePlace: () -> Unit = {},
    val messages: Flow<String> = emptyFlow(),
)

/** User write, photo-picker and typed-posts configuration for [MapRoute]. */
@Stable
data class MapWriteConfig(
    val controller: WriteController? = null,
    val photos: PhotoInput? = null,
    val photoLocationsPublic: Boolean = false,
    val onWrite: (WriteTarget, WriteIntent) -> Unit = { _, _ -> },
    val onSignInAgainForTypedPosts: (() -> Unit)? = null,
    val onOpenSaved: (() -> Unit)? = null,
    val typedPosts: Boolean = false,
    val typedPostsGrant: TypedPostsGrant = TypedPostsGrant.Unknown,
    val collectionMap: CollectionMapConfig? = null,
    val onUserLocation: (GeoPoint?) -> Unit = {},
)

/** One MapLibre render frame measurement and the number of raster layers in the live style. */
data class MapRenderStats(
    val encodingMicros: Long = -1L,
    val renderingMicros: Long = -1L,
    val drawCalls: Long = -1L,
    val totalDrawCalls: Long = -1L,
    val rasterLayers: Int = 0,
)

/** Map type and overlay layer selection for [MapRoute]. */
@Immutable
data class MapLayerConfig(
    val mapType: MapType = MapType.Default,
    val mapDetails: Set<MapDetail> = MapLayerChoice.DEFAULT_DETAILS,
    val onMapTypeChange: (MapType) -> Unit = {},
    val onMapDetailChange: (MapDetail, Boolean) -> Unit = { _, _ -> },
    val onMapRenderStats: ((MapRenderStats) -> Unit)? = null,
)

/** Opened GPX track state and actions for [MapRoute]. */
@Stable
data class MapTrackConfig(
    val track: OpenTrack? = null,
    val opening: Boolean = false,
    val onClose: () -> Unit = {},
    val onShare: (() -> Unit)? = null,
    val saved: Boolean = false,
    val onSave: (() -> Unit)? = null,
    val isRouteSaved: (Directions, String) -> Boolean = { _, _ -> false },
    val onSaveRoute: ((Directions, String) -> Unit)? = null,
    val savedMessages: Flow<SavedRouteMessage> = emptyFlow(),
    val messages: Flow<String> = emptyFlow(),
)

/** Downloaded region packs and Offline mode settings for [MapRoute]. */
@Stable
data class MapRegionConfig(
    val regions: Regions? = null,
    val offlineMode: Boolean = false,
    val onOfflineModeChange: (Boolean) -> Unit = {},
    val onOpenOfflineMaps: () -> Unit = {},
    val wifiOnly: Boolean = true,
)

/**
 * The live map: the first style of the server list for the current theme that loads, the user's
 * location on request, search ([search], null where it is not available), and the [MapScreen]
 * controls, with [health]'s missing parts named on top and [links]' opened place pinned, centred
 * and shown in a card.
 */
@Composable
fun MapRoute(
    servers: ServerLists,
    onOpenYou: () -> Unit,
    you: AccountUser? = null,
    updates: MapUpdateConfig = MapUpdateConfig(),
    health: MapMissingServices = MapMissingServices(),
    links: MapLinkConfig = MapLinkConfig(),
    search: SearchServices? = null,
    places: PlaceServices? = null,
    openIn: OpenInApps? = null,
    writes: MapWriteConfig = MapWriteConfig(),
    /** Opens a note to OpenStreetMap about a place; null where notes are not available. */
    onReportProblem: ((NoteTarget) -> Unit)? = null,
    /** Opens street view: at a place's photo facing the place, or where the map's coverage was tapped. */
    onOpenStreetView: (StreetViewStart) -> Unit = {},
    /** Offline maps: the map shows the area picker while they ask for one; null where there are none. */
    offline: OfflineMaps? = null,
    /** Shows the offline maps once a download started from the picker. */
    onDownloadStarted: () -> Unit = {},
    /** Called once the map has drawn its first whole view of a style from the list. */
    onMapDrawn: () -> Unit = {},
    /** Where the map opens: where the user left it at the last start; null for the whole world. */
    startView: MapView? = null,
    /** Called with each view the camera rests at, and the view when the map leaves the screen, to open there at the next start. */
    onViewRested: (MapView) -> Unit = {},
    /** Whether a route guiding the user speaks, as the user last switched it (kept in the settings). */
    voiceGuidance: Boolean = true,
    onVoiceGuidanceChange: (Boolean) -> Unit = {},
    layers: MapLayerConfig = MapLayerConfig(),
    tracks: MapTrackConfig = MapTrackConfig(),
    /** Settings → Zoom buttons: the map shows zoom in and out (they show anyway while an assistive service is on). */
    zoomButtons: Boolean = false,
    regions: MapRegionConfig = MapRegionConfig(),
    /** Settings → Local rules → Mushroom picking bans: mark banned days/hours closed and block sharing finds. */
    mushroomPickingBans: Boolean = true,
    onOpenMushroomPickingBans: () -> Unit = {},
    /** Opens Bookmarks to pick a start, destination or stop for route planning. */
    onPickRouteBookmark: ((RouteEndChoice) -> Unit)? = null,
    /** A place picked from Bookmarks for [RouteEndChoice]; cleared by [onConsumeRouteBookmark]. */
    pickedRouteBookmark: Pair<RouteEndChoice, PlaceRef>? = null,
    onConsumeRouteBookmark: () -> Unit = {},
    /** Optional device speech-recognition launcher for guidance search. */
    voiceQueryInput: VoiceQueryInput? = null,
    /** Keeps the last planned route and its stops across app restarts. */
    lastRoute: LastRouteStore? = null,
) {
    val dark = isAppDark
    val phone =
        regions.regions
            ?.downloads
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    // "Without a connection" is one state (net/Connection.kt): the map's styles, the offline icon and the download chip read it.
    val connected = rememberConnected()
    // What the Layers panel chose, and what of it the map can draw: a layer that needs a connection
    // keeps its choice in Offline mode and without a connection, but asks nothing and draws nothing.
    val layerChoice = MapLayerChoice(layers.mapType, layers.mapDetails, usable = connected && !regions.offlineMode)
    val shownDetails = layerChoice.shownDetails
    val hasRegions = phone != null && (phone.installed.isNotEmpty() || phone.world != null)
    // The custom areas on the phone whose map is whole: their map is the online style's kept copy, from
    // MapLibre's database. An area still downloading, paused or stopped would draw with holes.
    val areas = wholeAreaBounds(offline?.state?.collectAsStateWithLifecycle()?.value)
    // Where the camera rests (longitude, latitude, zoom, visible bounds): the start view until the map has moved.
    var rest by remember { mutableStateOf(if (startView == null) null else MapRestView(startView.lon, startView.lat, startView.zoom)) }
    val areaInView = customAreaInView(rest, areas, hasRegions)
    val sources =
        mapStyleList(
            mapStylesShown(servers),
            regionsStyle(dark),
            regions.offlineMode,
            hasRegions,
            connected = connected,
            areaInView = areaInView,
        )
    val styleRetry = rememberMapStyleRetry(sources, connected)
    val fallback = styleRetry.fallback
    val locationState = rememberLocationState(provider = rememberDefaultLocationProvider())
    ReportUserLocation(locationState.lastLocation?.position?.let { GeoPoint(it.latitude, it.longitude) }, writes)
    // A point of interest or Pubky place tapped on the map, or a pin dropped by a long-press; kept on rotation.
    var tapped by rememberSaveable(stateSaver = PlaceRefSaver) { mutableStateOf<PlaceRef?>(null) }
    // The place whose sheet hosts the open route, so browsing another place can return to it.
    var routeHostPlace by rememberSaveable(stateSaver = PlaceRefSaver) { mutableStateOf<PlaceRef?>(null) }
    var choosingEnd by rememberSaveable(stateSaver = RouteEndChoiceSaver) { mutableStateOf<RouteEndChoice?>(null) }
    var pickingMapEnd by rememberSaveable(stateSaver = RouteEndChoiceSaver) { mutableStateOf<RouteEndChoice?>(null) }
    val linkedPlace = links.linkedPlace
    val searchState =
        search
            ?.controller
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val selected = searchState?.selected?.takeIf { searchState.mode == SearchMode.Selected }
    val openCardPoint by produceState<Pair<String, GeoPoint>?>(null, places) {
        val pages = places?.pages ?: return@produceState
        pages.state
            .map { page ->
                val p = page?.card?.point ?: return@map null
                page.place.uri to p
            }.distinctUntilChanged()
            .collect { value = it }
    }
    val currentShownPlace =
        when {
            places == null -> null
            selected != null -> selected.place
            linkedPlace.opening -> null
            linkedPlace.place != null && !linkedPlace.place.viewOnly -> linkedPlace.place
            else -> tapped
        }
    // Only a place is pinned: a map view or a search near a point only moves the camera.
    val pinnedPoint by rememberUpdatedState(
        resolvedPinnedPoint(
            pickingMapEnd = pickingMapEnd != null,
            linkedPlace = linkedPlace,
            tapped = tapped,
            shownPlace = currentShownPlace,
            openCardPoint = openCardPoint,
        ),
    )
    // The point whose pin has grown in: kept while the map is away (another page, a turned phone), so
    // the pin of a place still open stands at its size when the map comes back; forgotten with the pin.
    var grownPin by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(pinnedPoint == null) { if (pinnedPoint == null) grownPin = null }
    val layerState =
        places
            ?.layer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val pubkyPlacesOn = MapDetail.PubkyPlaces in shownDetails
    val pubkyPlaces by rememberUpdatedState(layerState?.takeUnless { it.hidden || !pubkyPlacesOn }?.places.orEmpty())
    val own =
        writes.controller
            ?.own
            ?.collectAsStateWithLifecycle()
            ?.value
    val saved = own?.saved.orEmpty()
    val bookmarksOn = MapDetail.Bookmarks in shownDetails
    val savedPins by rememberUpdatedState(remember(saved, bookmarksOn) { if (bookmarksOn) savedPins(saved) else emptyList() })
    val collectionData by rememberUpdatedState(
        shownCollectionOf(
            writes.collectionMap?.shownUri,
            own ?: to.pubky.maps.write
                .OwnData(),
        ),
    )
    val onCollectionPinSelect = remember { mutableStateOf<(CollectionMapPlace) -> Unit>({}) }
    var clusterTarget by remember { mutableStateOf<Position?>(null) }
    val poiTiles = remember { PoiTiles() }
    val scope = rememberCoroutineScope()
    val recents =
        search
            ?.recents
            ?.entries
            ?.collectAsStateWithLifecycle()
            ?.value
            .orEmpty()
    val directions = places?.directions
    val directionsState =
        directions
            ?.directions
            ?.collectAsStateWithLifecycle()
            ?.value
    val foundRoute = directionsState?.status as? RouteStatus.Found
    val foundTransit = directionsState?.status as? RouteStatus.TransitFound
    val routePoints by rememberUpdatedState(foundRoute?.route?.points)
    val selectedTransit by rememberUpdatedState(directionsState?.shownTransitLine)
    val focusedTransitStop by rememberUpdatedState(directionsState?.focusedTransitStop)
    // The route whose line has drawn in: kept while the map is away (another page, a turned phone), so
    // the line of a route still open stands whole when the map comes back.
    var drawnRoute by rememberSaveable { mutableStateOf<String?>(null) }
    val routeKey by rememberUpdatedState(directionsState?.let(::routeLineKey))
    val markedStep by rememberUpdatedState(directionsState?.markedStep?.at)
    val visibleStops by rememberUpdatedState(visibleRouteStops(directionsState))
    val routeStart by rememberUpdatedState(directionsState?.from?.point)
    // While a route guides the user, tapping a place opens an "Add stop" card over the bar instead
    // of closing the active navigation route; panning stops follow-mode until Re-centre is tapped.
    // A place a link opens is asked for, and still ends the guidance.
    val guiding by rememberUpdatedState(directionsState?.guiding == true)
    // While the area picker or foraging square picker is open the map only frames the pick: taps and long-presses open nothing.
    val pickingAreaState = remember { mutableStateOf(false) }
    val pickingArea by pickingAreaState
    val shownTrack by rememberUpdatedState(tracks.track?.track)

    // The point marked on the track's elevation profile, on the map too; cleared when its card goes.
    // Read only where it is drawn, so a drag along the profile recomposes the mark, not this screen.
    var trackMark by rememberSaveable(stateSaver = TrackMarkAtSaver) { mutableStateOf<TrackMarkAt?>(null) }
    val openTrack by rememberUpdatedState(tracks.track)
    var savedPinJob by remember { mutableStateOf<Job?>(null) }
    val currentLinkedPlace by rememberUpdatedState(linkedPlace)
    LaunchedEffect(linkedPlace.generation) { savedPinJob?.cancel() }
    var onMapRoutePick by remember { mutableStateOf<((PlaceRef) -> Unit)?>(null) }
    var guidedTappedPlace by remember { mutableStateOf<PlaceRef?>(null) }
    val transitGuiding by rememberUpdatedState(directionsState?.guiding == true && directionsState.mode == TravelMode.Transit)

    fun openMapPlace(place: PlaceRef) {
        val pickHandler = onMapRoutePick
        if (pickHandler != null && place.point != null) {
            pickHandler(place)
            return
        }
        savedPinJob?.cancel()
        search?.controller?.close()
        links.onClosePlace()
        tapped = place
    }

    fun openTapped(place: PlaceRef) {
        if (pickingArea) return
        if (guiding) {
            if (!transitGuiding && place.point != null) guidedTappedPlace = place
            return
        }
        openMapPlace(place)
    }

    val openStreetView by rememberUpdatedState(onOpenStreetView)
    val foraging =
        rememberForagingMapState(
            places = places,
            servers = servers,
            shownDetails = shownDetails,
            guiding = { guiding },
            onPrepareOpen = {
                search?.controller?.close()
                links.onClosePlace()
                tapped = null
            },
        )
    val detailLayers =
        rememberMapDetailLayers(
            places = places,
            servers = servers,
            layerChoice = layerChoice,
            currentStyleUrl = fallback.current?.url,
            foraging = foraging,
            offlineMode = regions.offlineMode,
            hasRegionsSetting = regions.regions != null,
            layers = layers,
            onOfflineModeChange = regions.onOfflineModeChange,
        )
    val noMotion = reducedMotion()
    // Pins while search is open; the picked result also when its card shows.
    val searchPins by rememberUpdatedState(searchState?.takeIf { it.mode != SearchMode.Idle })
    // A phone's search page covers the map while you type; beside a wide screen's panel the pins are in view all along.
    val wideScreen =
        with(LocalDensity.current) {
            LocalWindowInfo.current.containerSize.width
                .toDp()
        } >= SidePanelMinWidth
    val pinsUnderPage by rememberUpdatedState(searchState?.mode == SearchMode.Editing && !wideScreen)
    val satelliteWindow =
        remember {
            val initialCam = startView?.toCameraPosition() ?: WorldCamera
            mutableStateOf<SatelliteLayerWindow?>(
                if (detailLayers.satelliteActive) {
                    SatelliteLayerWindow(
                        boxes = listOf(fallbackSatelliteViewBox(initialCam.center.latitude, initialCam.center.longitude)),
                        includeRegional = initialCam.zoom >= SATELLITE_REGIONAL_DECLARE_MIN_ZOOM,
                    )
                } else {
                    null
                },
            )
        }
    val mapState =
        rememberMapState(
            baseStyle = styleRetry.current?.let { BaseStyle.Uri(it.url) } ?: BaseStyle.Empty,
            // Read once: later views are kept by the map's own saved state (rotation, Settings).
            initialCameraPosition = rememberInitialCamera(startView),
        ) {
            // The map type over the base map's roads and areas, the overlays over it, all under its labels.
            detailLayers.typeTiles.value?.let { (type, server) ->
                val window = satelliteWindow.value
                MapTypeTiles(
                    type,
                    server,
                    overlayAnchor = poiTiles.base?.overlayAnchor,
                    satelliteAnchor = poiTiles.base?.satelliteAnchor,
                    satelliteServers = servers[Service.Satellite],
                    satelliteViewBoxes = window?.boxes,
                    satelliteIncludeRegional = window?.includeRegional ?: false,
                    reducedMotion = noMotion,
                )
            }
            for ((detail, server) in detailLayers.overlayTiles.value) {
                DetailTiles(detail, server, overlayAnchor = poiTiles.base?.overlayAnchor, reducedMotion = noMotion)
            }
            // Over the base map's fills, roads, and bridges; under its labels after them, the route, and every pin.
            detailLayers.photoTiles.value?.let { StreetPhotoCoverage(it, overlayAnchor = poiTiles.base?.overlayAnchor) }
            detailLayers.trailWays.value?.let { shown ->
                TrailLines(
                    shown,
                    under = poiTiles.base?.overlayAnchor,
                    onSelect = { trail, at -> openTapped(trail.toPlaceRef(at)) },
                )
            }
            // Under a route, the location dot and every pin.
            shownTrack?.let { TrackLine(it) }
            // On the track's line, under a route and every pin.
            val markPoint = remember(openTrack, trackMark) { trackMarkPoint(openTrack, trackMark) }
            markPoint?.let { TrackProfileMark(it) }
            // Under the location dot and every pin.
            routePoints?.let { points ->
                RouteLine(points, drawn = routeLineDrawn(drawnRoute, routeKey), onDrawn = { drawnRoute = routeKey })
            }
            selectedTransit?.let { itinerary ->
                TransitRouteLine(itinerary, dark = dark, focusedStop = focusedTransitStop)
            }
            routeStart?.let { RouteStartMark(it) }
            RouteStopPins(visibleStops.first, firstNumber = visibleStops.second, onSelect = if (guiding) null else ::openTapped)
            UserLocationIndicator(locationState)
            // The Pubky places the base map has as points of interest are drawn highlighted; the others are dots.
            val pubkyPois = remember(pubkyPlaces, poiTiles.base, poiTiles.found) { poiTiles.split(pubkyPlaces) }
            val poiBase = poiTiles.base
            // Under the highlights: a highlighted point is drawn in their place.
            poiBase?.let { AddedBasePois(it, dark = dark, satellite = detailLayers.satelliteActive) }
            // Over the base map's points of interest, under the highlights; a Pubky place or a
            // bookmark keeps its own badge.
            if (poiBase != null && MapDetail.Outdoor in shownDetails) {
                val drawn =
                    remember(pubkyPois, savedPins) { categoryUnmarkedIds(emptyList(), null, pubkyPois.highlights, savedPins) }
                OutdoorPins(poiBase, drawn, onSelect = ::openTapped)
            }
            // On the base map's icons of their places, under its street names, the Pubky highlights and every pin.
            detailLayers.wheelchairPlaces.value?.let { shown ->
                WheelchairPins(shown, under = poiBase?.streetNames, onSelect = { place -> openTapped(place.toPlaceRef()) })
            }
            detailLayers.veganPlaces.value?.let { shown ->
                VeganPins(shown, under = poiBase?.streetNames, onSelect = { place -> openTapped(place.toPlaceRef()) })
            }
            foraging.cellsState.value?.let { shown ->
                ForagingPins(shown, under = poiBase?.streetNames, onSelect = foraging.openCell)
            }
            foraging.forestsState.value?.let { shown ->
                ForagingForestPins(shown, under = poiBase?.streetNames, onSelect = foraging.openForest)
            }
            foraging.findsState.value?.let { shown ->
                ForagingFindPins(shown, under = poiBase?.streetNames, onSelect = foraging.openFind)
            }
            foraging.pickedCellState.value?.let { picked ->
                ForagingFindPickerPin(picked, under = poiBase?.streetNames)
            }
            if (poiBase != null && pubkyPois.highlights.isNotEmpty()) {
                PubkyPoiHighlights(
                    poiBase,
                    pubkyPois,
                    poiTiles.icons,
                    dark = dark,
                    satellite = detailLayers.satelliteActive,
                    onSelect = { place -> openTapped(place.toPlaceRef()) },
                    onDrawnSources = { poiTiles.drawnSources = it },
                )
            }
            if (pubkyPois.dots.isNotEmpty()) {
                MapPlacesPins(
                    pubkyPois,
                    onSelect = { place -> openTapped(place.toPlaceRef()) },
                    onCluster = { clusterTarget = it },
                )
            }
            // Above the Pubky places, under the track's waypoints and the bookmarks.
            val btcPlaces = detailLayers.btcMapPlaces.value
            val btcOsmPlaces = detailLayers.bitcoinOsmPlaces.value
            if (btcPlaces != null || btcOsmPlaces != null) {
                BitcoinPins(
                    places = btcPlaces.orEmpty(),
                    osmPlaces = btcOsmPlaces.orEmpty(),
                    onSelect = { place -> place.toPlaceRef()?.let(::openTapped) },
                    onCluster = { clusterTarget = it },
                )
            }
            // The open track's waypoints: above the Pubky places, under the bookmarks and the opened place's pin.
            shownTrack?.waypoints?.takeIf { it.isNotEmpty() }?.let { waypoints ->
                TrackWaypoints(
                    waypoints,
                    font = poiBase?.font,
                    dark = dark || detailLayers.satelliteActive,
                    onSelect = { waypoint -> openTapped(waypointPlace(waypoint)) },
                )
            }
            // Typed posts' current conditions (experimental): composed only while their switch is on.
            val typed = places?.typed
            if (writes.typedPosts && typed != null) {
                TypedConditionDots(typed, writes.controller) { dot ->
                    openTapped(
                        PlaceRef(uri = dot.place, name = null, point = dot.point, osm = osmIdFromUrl(dot.place), source = PlaceSource.Map),
                    )
                }
            }
            // Above the Pubky places, under the opened place's pin (drawn on a saved place when it is opened).
            val shownCollection = collectionData
            if (shownCollection != null) {
                CollectionPins(shownCollection.places, onSelect = { onCollectionPinSelect.value(it) })
            }
            if (savedPins.isNotEmpty() && shownCollection == null) {
                SavedPins(
                    savedPins,
                    onSelect = select@{ entry ->
                        if (mapTapBlocked(transitGuiding, pickingArea)) return@select
                        savedPinJob?.cancel()
                        if (entry.pointPage || osmIdFromUrl(entry.place) != null || places?.findOverturePlace == null) {
                            openTapped(entry.toPlaceRef())
                        } else {
                            val startGen = currentLinkedPlace.generation
                            savedPinJob =
                                scope.launch {
                                    val ovRef = places.findOverturePlace.invoke(entry.place)
                                    if (currentLinkedPlace.generation != startGen) return@launch
                                    openTapped(ovRef ?: entry.toPlaceRef())
                                }
                        }
                    },
                )
            }
            pinnedPoint?.let { point -> PlacePin(point, grown = grownPin == point.pinKey(), onGrown = { grownPin = point.pinKey() }) }
            // Above the place's pin: the route's last step (its first, swapped) is at the place.
            markedStep?.let { RouteStepMark(it) }
            searchPins?.let { pins ->
                if (search != null) {
                    val pick = { result: SearchResult -> if (!mapTapBlocked(guiding, pickingArea)) search.controller.select(result) }
                    // Under the results' pins: every other place of a category search in view.
                    val category = pins.categoryOnMap
                    if (poiBase != null && category != null) {
                        val pinned =
                            remember(pins.results, pins.selected, pubkyPois, savedPins) {
                                categoryUnmarkedIds(pins.results, pins.selected, pubkyPois.highlights, savedPins)
                            }
                        CategoryPins(poiBase, category, pinned, onSelect = pick)
                    }
                    // A place picked from those marks is no row of the list, and gets its pin too.
                    val pinnedResults =
                        remember(pins.results, pins.selected) {
                            pins.selected?.takeIf { notListed(it, pins.results) }?.let { pins.results + it } ?: pins.results
                        }
                    // They come in again each time the results come on the map from a phone's search page.
                    SearchPins(pinnedResults, pins.selected, shownKey = pinsUnderPage, onSelect = pick)
                }
            }
        }

    val moves = rememberCameraMoves(mapState)
    // The compass shows while the map is turned or tilted.
    val chrome = rememberMapChromeState()
    LaunchedEffect(mapState) {
        snapshotFlow { mapState.cameraPosition.let { it.bearing != 0.0 || it.pitch != 0.0 } }.collect { chrome.turned = it }
    }

    TrackPubkyPois(poiTiles, mapState, pubkyPlaces, places?.styleIcons)
    DensePois(mapState)
    SatelliteOverlay(mapState, active = detailLayers.satelliteActive)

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

    val mapRenderStatsCallback by rememberUpdatedState(layers.onMapRenderStats)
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

    val snackbarHostState = remember { SnackbarHostState() }
    val myLocation = rememberMyLocationAction(locationState, mapState, moves, snackbarHostState)

    val place = linkedPlace.place
    LaunchedEffect(links.messages) { links.messages.collect { snackbarHostState.showOnly(it) } }
    LaunchedEffect(tracks.messages) { tracks.messages.collect { snackbarHostState.showOnly(it) } }
    LaunchedEffect(tracks.savedMessages) {
        tracks.savedMessages.collectLatest { message ->
            snackbarHostState.currentSnackbarData?.dismiss()
            val result =
                snackbarHostState.showSnackbar(
                    message = message.text,
                    actionLabel = message.undo?.let { "Undo" },
                    duration = SnackbarDuration.Short,
                )
            if (result == SnackbarResult.ActionPerformed) message.undo?.invoke()
        }
    }
    // A write that could not be made, or that waits for a connection, says so.
    writes.controller?.let { WriteMessages(it, snackbarHostState) }
    // A place from a link or a search replaces a tapped one (multi-stop routes set tapped themselves).
    var handledLinkGeneration by remember { mutableIntStateOf(0) }
    LaunchedEffect(linkedPlace.placedAt, linkedPlace.opening, linkedPlace.route, linkedPlace.generation) {
        if (linkedPlace.route == null && (linkedPlace.opening || linkedPlace.place != null)) {
            tapped = null
            if (linkedPlace.generation != handledLinkGeneration && directions?.directions?.value?.guiding != true) {
                directions?.close()
            }
            handledLinkGeneration = linkedPlace.generation
        }
    }
    LaunchedEffect(clusterTarget) {
        val target = clusterTarget ?: return@LaunchedEffect
        clusterTarget = null
        moves.step(CameraUpdate(center = target, zoom = mapState.cameraPosition.zoom + 2))
    }
    // The Pubky places layer asks Pinakes when the camera rests.
    // Held while the page of typed coordinates or a dropped pin is open and the user has not moved the map (see layerMayAsk).
    val layerHeld = remember { mutableStateOf(false) }
    if (places != null && pubkyPlacesOn) {
        LaunchedEffect(mapState, places) {
            snapshotFlow { if (mapState.isCameraMoving) null else mapState.viewport }
                .filterNotNull()
                .collectLatest { viewport ->
                    delay(CAMERA_REST_MS)
                    if (layerHeld.value) return@collectLatest
                    val view =
                        viewBox(
                            viewport.visibleBounds.west,
                            viewport.visibleBounds.south,
                            viewport.visibleBounds.east,
                            viewport.visibleBounds.north,
                        )
                    // A view across the antimeridian is left out (no box can say it to Pinakes).
                    if (view != null) places.layer.onCameraIdle(view, viewport.cameraPosition.zoom)
                }
        }
    }

    DetailLayersIdleEffects(
        mapState = mapState,
        places = places,
        shownDetails = shownDetails,
        overpassServers = detailLayers.overpassServers,
        online = layerChoice.usable,
        layerHeld = layerHeld,
    )

    val mapSearch =
        if (search != null && searchState != null) {
            rememberMapSearch(search, searchState, recents, mapState, moves, locationState, links.onClosePlace, writes.onOpenSaved)
                .copy(
                    // Places from the offline maps are the map's own data: its credits name them.
                    credits = searchCredits(servers, searchState),
                )
        } else {
            null
        }
    // Searching closes a tapped place.
    val searchOpen = searchState != null && searchState.mode != SearchMode.Idle
    LaunchedEffect(searchOpen) { if (searchOpen) tapped = null }
    LaunchedEffect(searchOpen, linkedPlace.opening, place, tapped, guiding) {
        if (searchOpen || linkedPlace.opening || (place != null && !place.viewOnly) || tapped != null || guiding) {
            foraging.clearSelection()
        }
    }

    // The place page: a search pick, else a place a link opened, else a tapped one.
    val shown: ShownPlace? =
        when {
            places == null -> {
                null
            }

            selected != null -> {
                ShownPlace(
                    selected.place,
                    SheetStop.Half,
                    onClose = {
                        search.controller.closeCard()
                        if (directionsState != null && selected.place.uri != directionsState.placeUri && routeHostPlace != null) {
                            tapped = routeHostPlace
                        }
                    },
                )
            }

            linkedPlace.opening -> {
                null
            }

            place != null && !place.viewOnly -> {
                ShownPlace(
                    place,
                    SheetStop.Half,
                    onClose = {
                        links.onClosePlace()
                        if (directionsState != null && place.uri != directionsState.placeUri && routeHostPlace != null) {
                            tapped = routeHostPlace
                        }
                    },
                    linkedPlace.provider,
                )
            }

            tapped != null -> {
                tapped?.let { current ->
                    ShownPlace(
                        current,
                        SheetStop.Lowest,
                        onClose = {
                            tapped =
                                if (directionsState != null && current.uri != directionsState.placeUri && routeHostPlace != null) {
                                    routeHostPlace
                                } else {
                                    null
                                }
                        },
                    )
                }
            }

            else -> {
                null
            }
        }
    var movedSinceShown by remember(shown?.place?.uri) { mutableStateOf(false) }
    LaunchedEffect(shown?.place?.uri) {
        // The first value is the reason of the move that is already over.
        snapshotFlow { mapState.cameraMoveReason }.drop(1).collect { if (it == CameraMoveReason.Gesture) movedSinceShown = true }
    }
    val held = !layerMayAsk(shown?.place?.source, movedSinceShown)
    SideEffect { layerHeld.value = held }
    // The map that a place page leaves in view (MapScreen reports it), with the place it was shown
    // for: a room measured for the place shown before is not this one's.
    var uncoveredMap by remember { mutableStateOf<Pair<String, DpRect>?>(null) }

    fun roomsOf(uri: String): Flow<DpRect?> = snapshotFlow { uncoveredMap?.takeIf { it.first == uri }?.second }

    // Whether the phone sheet is at its top stop, with the room the page leaves.
    var sheetAtTop by remember { mutableStateOf(false) }

    // How high the place card and the controls over it cover the map (MapScreen reports it), and the
    // opening of the track whose card was placed last: a cover measured for another card is not its.
    var cardCover by remember { mutableStateOf<Dp?>(null) }
    var trackCardPlacedFor by remember { mutableLongStateOf(-1L) }

    fun pageRoomsOf(uri: String): Flow<PageRoom?> =
        snapshotFlow { uncoveredMap?.takeIf { it.first == uri }?.second?.let { PageRoom(it, sheetAtTop) } }

    // Directions belong to their host place while open: keep them alive while browsing another
    // place (for Add stop), close them if the host closed or another place opened while guiding.
    val shownUri = shown?.place?.uri
    LaunchedEffect(directions, directionsState?.placeUri, shownUri, pickingMapEnd != null, linkedPlace.opening, guiding) {
        val open = directions?.directions?.value
        if (open == null) {
            routeHostPlace = null
            pickingMapEnd = null
            return@LaunchedEffect
        }
        if (shown != null && shown.place.uri == open.placeUri) {
            routeHostPlace = shown.place
        }
        if (guiding) {
            pickingMapEnd = null
            if (shownUri != null && shownUri != open.placeUri) directions.close()
        } else if (shownUri == null && !linkedPlace.opening && pickingMapEnd == null) {
            directions.close()
        }
    }
    LaunchedEffect(directionsState?.opening) {
        if (directionsState == null) snackbarHostState.currentSnackbarData?.dismiss()
    }
    val startController = search?.start
    // The Map data panel: the credits chip opens it, and so does the route sheet's More.
    val mapDataShown = rememberSaveable { mutableStateOf(false) }
    val mapDirections =
        rememberMapDirections(
            directions = directions,
            directionsState = directionsState,
            foundRoute = foundRoute,
            foundTransit = foundTransit,
            pageRoomsOf = ::pageRoomsOf,
            mapState = mapState,
            moves = moves,
            locationState = locationState,
            startController = startController,
            onChooseEnd = { choosingEnd = it },
            onOpenMapData = { mapDataShown.value = true },
            onOpenPlace = ::openTapped,
            onShareFile = links.onShareFile,
            openIn = openIn,
            routeHostPlace = routeHostPlace,
            offlineMode = regions.offlineMode,
            onTurnOffOfflineMode = { regions.onOfflineModeChange(false) },
            snackbarHostState = snackbarHostState,
            scope = scope,
        )
    val startDirections = mapDirections.startDirections
    val directionsUi =
        mapDirections.directionsUi?.let { ui ->
            tracks.onSaveRoute?.let { saveRoute ->
                ui.copy(
                    isRouteSaved = { name -> tracks.isRouteSaved(ui.directions, name) },
                    onSaveRoute = { name -> saveRoute(ui.directions, name) },
                )
            } ?: ui
        }

    // Keep the last route with its stops across app restarts, and restore it once on cold start
    // when nothing else (a shared link, a GPX file, an open place or search) took the screen first.
    val keptRouteState = lastRoute?.state?.collectAsStateWithLifecycle()?.value ?: KeptRouteState.Read(null)
    var restoredLastRoute by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(keptRouteState, directions, startDirections, linkedPlace.opening, tracks.opening) {
        val read = keptRouteState as? KeptRouteState.Read ?: return@LaunchedEffect
        if (restoredLastRoute) return@LaunchedEffect
        val kept = read.route
        if (kept == null) {
            restoredLastRoute = true
            return@LaunchedEffect
        }
        if (directions == null || startDirections == null) return@LaunchedEffect
        if (linkedPlace.opening || tracks.opening) return@LaunchedEffect
        restoredLastRoute = true
        if (shown != null ||
            linkedPlace.place != null ||
            linkedPlace.route != null ||
            tracks.track != null ||
            searchOpen ||
            directionsState != null
        ) {
            return@LaunchedEffect
        }
        val point = kept.place.point ?: return@LaunchedEffect
        if (kept.from != null) directions.chooseStart(kept.from) else directions.clearStart()
        tapped = kept.place
        routeHostPlace = kept.place
        startDirections(kept.place.uri, point, kept.place.osm, kept.reversed, kept.stops, kept.mode)
    }
    LaunchedEffect(restoredLastRoute, directionsState, routeHostPlace) {
        if (!restoredLastRoute || lastRoute == null) return@LaunchedEffect
        val open = directionsState
        if (open == null) {
            lastRoute.save(null)
        } else {
            val host =
                routeHostPlace?.takeIf { it.uri == open.placeUri && it.point != null }
                    ?: PlaceRef(
                        uri = open.placeUri,
                        name = null,
                        point = open.place,
                        osm = open.placeOsm,
                        source = PlaceSource.Map,
                    )
            lastRoute.save(
                KeptRoute(
                    place = host,
                    mode = open.mode,
                    reversed = open.reversed,
                    from = open.from,
                    stops = if (open.guiding) open.stopsAhead else open.stops,
                ),
            )
        }
    }

    fun applyPickedRoutePlace(
        choice: RouteEndChoice,
        picked: PlaceRef,
    ) {
        val dir = directions ?: return
        val point = picked.point ?: return
        when (choice) {
            RouteEndChoice.Other -> {
                dir.routeFrom(RouteStart(picked.uri, point, picked.title, picked.osm))
            }

            RouteEndChoice.Place -> {
                val next = directionsForPickedPlace(picked, dir.directions.value)
                if (next != null && startDirections != null) {
                    search?.controller?.close()
                    links.onClosePlace()
                    tapped = picked
                    startDirections(
                        next.uri,
                        next.to,
                        next.osm,
                        next.reversed,
                        dir.directions.value
                            ?.stops
                            .orEmpty(),
                    )
                }
            }

            RouteEndChoice.AddStop -> {
                dir.addStop(RouteStop(picked.uri, point, picked.title, picked.osm))
            }

            is RouteEndChoice.ReplaceStop -> {
                dir.replaceStop(choice.index, RouteStop(picked.uri, point, picked.title, picked.osm))
            }
        }
    }
    SideEffect {
        val choice = pickingMapEnd
        onMapRoutePick =
            if (choice != null) {
                { picked ->
                    pickingMapEnd = null
                    applyPickedRoutePlace(choice, picked)
                }
            } else {
                null
            }
    }
    LaunchedEffect(pickedRouteBookmark) {
        val (choice, pickedPlace) = pickedRouteBookmark ?: return@LaunchedEffect
        onConsumeRouteBookmark()
        choosingEnd = null
        search?.start?.close()
        applyPickedRoutePlace(choice, pickedPlace)
    }
    if (pickingMapEnd != null) {
        SystemBack {
            startController?.startEditing()
            choosingEnd = pickingMapEnd
            pickingMapEnd = null
        }
    }

    // A place opened from a link: the map moves to it once per opening, into the middle of the map
    // its page leaves in view. Saved, so returning from Settings or recreating the activity keeps
    // where the user has moved the map since; a place shown in a new process has a placedAt of its own
    // (LinkedPlaceState.placedAt), so the map moves to it also when it first composes with it.
    var centredAt by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(linkedPlace.placedAt) {
        if (linkedPlace.placedAt == centredAt) return@LaunchedEffect
        centredAt = linkedPlace.placedAt
        if (linkedPlace.route != null) return@LaunchedEffect
        val point = place?.point ?: return@LaunchedEffect
        mapState.moveToPlace(moves, point, place.zoom ?: PLACE_ZOOM, rooms = roomsOf(place.uri).takeIf { shown?.place?.uri == place.uri })
    }
    var centredCardUri by rememberSaveable { mutableStateOf<String?>(null) }
    val shownPlaceUri = shown?.place?.uri
    val shownCardPoint =
        shown
            ?.place
            ?.takeIf { it.point == null && !it.pointIsView && it.query == null }
            ?.let { current -> openCardPoint?.takeIf { it.first == current.uri }?.second }
    LaunchedEffect(shownPlaceUri) {
        if (shownPlaceUri == null) centredCardUri = null
    }
    LaunchedEffect(shownPlaceUri, shownCardPoint) {
        val current = shown?.place ?: return@LaunchedEffect
        val point = shownCardPoint ?: return@LaunchedEffect
        if (centredCardUri == current.uri) return@LaunchedEffect
        centredCardUri = current.uri
        mapState.moveToPlace(moves, point, current.zoom ?: PLACE_ZOOM, rooms = roomsOf(current.uri))
    }
    var openedRouteAt by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(linkedPlace.placedAt, linkedPlace.route, directions, startDirections) {
        val linkedRoute = linkedPlace.route ?: return@LaunchedEffect
        if (linkedPlace.placedAt == openedRouteAt) return@LaunchedEffect
        val dir = directions ?: return@LaunchedEffect
        val startDir = startDirections ?: return@LaunchedEffect
        if (searchOpen) {
            openedRouteAt = linkedPlace.placedAt
            links.onClosePlace()
            return@LaunchedEffect
        }
        openedRouteAt = linkedPlace.placedAt
        val area = mapState.searchArea()
        val geocode = search?.geocodeStop

        suspend fun resolveStop(stop: LinkStop): Pair<GeoPoint, PlaceRef?>? {
            stop.point?.let { return it to null }
            val q = stop.query?.takeIf { it.isNotBlank() } ?: return null
            val found = geocode?.invoke(q, area) ?: return null
            val pt = found.point ?: return null
            return pt to found
        }
        val resolvedDest = resolveStop(linkedRoute.destination)
        if (searchOpen) {
            links.onClosePlace()
            return@LaunchedEffect
        }
        if (resolvedDest == null) {
            links.onClosePlace()
            snackbarHostState.showOnly("Could not find the destination")
            return@LaunchedEffect
        }
        val destPoint = resolvedDest.first
        val destRef =
            resolvedDest.second ?: PlaceRef(
                uri = place?.uri ?: geoUri(destPoint),
                name = place?.name ?: linkedRoute.destination.name ?: linkedRoute.destination.query,
                point = destPoint,
                osm = place?.osm,
                source = place?.source ?: PlaceSource.LinkText,
            )
        var unresolvedStops = 0
        val originStart =
            linkedRoute.origin?.let { orig ->
                val resolved = resolveStop(orig)
                if (resolved == null) {
                    unresolvedStops++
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
            linkedRoute.waypoints.take(MAX_ROUTE_STOPS).mapNotNull { wp ->
                val resolved = resolveStop(wp)
                if (resolved == null) {
                    unresolvedStops++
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
        if (searchOpen) {
            links.onClosePlace()
            return@LaunchedEffect
        }
        if (originStart != null) dir.chooseStart(originStart) else dir.clearStart()
        val mode = linkedRoute.mode?.toRoutingMode()
        tapped = destRef
        routeHostPlace = destRef
        links.onClosePlace()
        startDir(destRef.uri, destPoint, destRef.osm, false, stops, mode)
        if (unresolvedStops > 0) {
            snackbarHostState.showOnly("Could not find one or more stops")
        }
    }
    // A picked search result: the map moves to it, the same way, once per pick (SearchState.pickToMoveTo):
    // going back to its card or coming back from Settings keeps where the user has moved the map since.
    // Leaving the card (Back, the bar, a pin, a link) stops a move still waiting for the page's room.
    // A move cut short (the card left, Settings opened or the screen rotated during the wait or the
    // animation) counts as done: moving later, when the user may have moved the map, would undo that.
    LaunchedEffect(searchState?.pickToMoveTo) {
        val pick = searchState?.pickToMoveTo ?: return@LaunchedEffect
        val picked = selected?.place ?: return@LaunchedEffect
        try {
            val point = picked.point ?: return@LaunchedEffect
            mapState.moveToPlace(
                moves,
                point,
                picked.zoom ?: PLACE_ZOOM,
                rooms =
                    roomsOf(picked.uri).takeIf {
                        shown?.place?.uri ==
                            picked.uri
                    },
            )
        } finally {
            search.controller.mapMoved(pick)
        }
    }
    // A place tapped on the map opens its sheet or panel over the map, maybe over the place: once the
    // sheet has opened, a place it hides moves to the middle of the map left in view, as in Google
    // Maps (keepTappedInView). Once per tap and map size (saved, see keptInViewKey); not after the user
    // moved the map or the sheet. Search picks and links move the map themselves (moveToPlace).
    var keptInView by rememberSaveable { mutableStateOf<String?>(null) }
    // The user moved the open place's sheet (a drag, a tap on its handle) since it was tapped.
    var sheetMoved by remember { mutableStateOf(false) }
    LaunchedEffect(tapped == null) { if (tapped == null) keptInView = null }
    val tappedShown = tapped?.takeIf { shown?.place?.uri == it.uri }
    LaunchedEffect(tappedShown) {
        val place = tappedShown ?: return@LaunchedEffect
        val point = place.point ?: return@LaunchedEffect
        val pages = places?.pages ?: return@LaunchedEffect
        sheetMoved = false
        keepTappedInView(
            uri = place.uri,
            point = point,
            rooms = roomsOf(place.uri),
            pageDone = pages.state.map { page -> page?.place?.uri == place.uri && page.loading.isEmpty() },
            userMoved =
                snapshotFlow { sheetMoved || (mapState.isCameraMoving && mapState.cameraMoveReason == CameraMoveReason.Gesture) },
            map = mapState.keepInViewMap(moves),
            kept = { keptInView },
            onKept = { keptInView = it },
        )
    }
    val placePage =
        places?.let {
            rememberPlacePage(
                it,
                shown,
                mapSearch?.userLocation,
                links.onSharePlace,
                openIn,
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
                            tapped = routeHostPlace
                        }
                    },
                onReportProblem,
                onNotHere =
                    shown?.place?.takeIf { it.source == PlaceSource.Overture }?.overtureId?.let { ovId ->
                        {
                            val fromSearch = selected?.place?.overtureId == ovId
                            writes.controller?.hideOverture(ovId)
                            search?.controller?.hideOverture(ovId)
                            if (!fromSearch) shown.onClose()
                            scope.launch {
                                snackbarHostState.currentSnackbarData?.dismiss()
                                val result =
                                    snackbarHostState.showSnackbar(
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
                onOpenStreetView = onOpenStreetView,
                typedPosts = writes.typedPosts,
                typedPostsGrant = writes.typedPostsGrant,
                opening = linkedPlace.opening,
                offlineMode = regions.offlineMode,
            ) {
                sheetMoved = true
            }
        }
    // After the place page: its Back (close the place) is composed first, so guidance's Back (end the
    // guidance) is the one composed last and gets the system back also when both come in one pass
    // (the activity recreated while guiding).
    val pageTitle =
        places
            ?.pages
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
            ?.takeIf { it.place.uri == directionsState?.placeUri }
            ?.title
    val guidancePlaceName =
        if (directionsState?.reversed == true) {
            directionsState.from?.name ?: "your location"
        } else {
            pageTitle ?: shown?.place?.title ?: "the place"
        }
    val guidance =
        directions?.let {
            rememberGuidance(
                it,
                directionsState,
                guidancePlaceName,
                locationState,
                mapState,
                moves,
                voice = voiceGuidance,
                onVoiceChange = onVoiceGuidanceChange,
                offlineMode = regions.offlineMode,
                alongRouteSearch = search?.alongRoute,
                voiceInput = voiceQueryInput,
                guidedTappedPlace = guidedTappedPlace,
                onClearGuidedTappedPlace = { guidedTappedPlace = null },
                snackbarHostState = snackbarHostState,
            )
        }
    // After the place page and the map's search: its Back (close the start search) is composed last.
    val startSearch =
        if (search != null && startController != null && directions != null) {
            rememberStartSearch(
                controller = startController,
                recents = search.recents,
                directions = directions,
                open = directionsState?.takeIf { it.placeUri == shown?.place?.uri },
                choosing = choosingEnd,
                onDone = { choosingEnd = null },
                mapState = mapState,
                userLocation = locationState.lastLocation?.position?.let { GeoPoint(it.latitude, it.longitude) },
                // Places from the offline maps are the map's own data, as for the map's search.
                creditsFor = { searchCredits(servers, it) },
                // Another place in this place's stead: its page opens with directions the same way round.
                onPickPlace = { picked ->
                    val next = directionsForPickedPlace(picked.place, directionsState)
                    if (next != null && startDirections != null) {
                        openTapped(picked.place)
                        startDirections(next.uri, next.to, next.osm, next.reversed, directionsState?.stops.orEmpty())
                    }
                },
                onYourLocation = {
                    val open = directionsState
                    if (open != null && startDirections != null) {
                        directions.leaveStart()
                        startDirections.again(open)
                    }
                },
                onOpenBookmarks = onPickRouteBookmark,
                onChooseOnMap = { choice -> pickingMapEnd = choice },
            )
        } else {
            null
        }
    // The area on screen goes offline in the style on screen and the other theme's of the same server.
    val areaPicker =
        offline?.let {
            rememberAreaPicker(
                offline = it,
                mapState = mapState,
                styleUrls = listOfNotNull(fallback.current?.url, fallback.otherTheme(servers.mapStyles(!dark))?.url),
                onDownloadStarted = onDownloadStarted,
            )
        }
    LaunchedEffect(areaPicker != null) {
        if (areaPicker == null) return@LaunchedEffect
        search?.controller?.close()
        links.onClosePlace()
        tapped = null
        foraging.clearSelection()
    }
    val pickedForagingCell =
        foragingIdleEffects(
            mapState = mapState,
            places = places,
            servers = servers,
            foraging = foraging,
            online = layerChoice.usable,
            layerHeld = layerHeld,
            areaPickerOpen = areaPicker != null,
            typedPosts = writes.typedPosts,
            writes = writes.controller,
        )
    // An offline map's area the user asked to see (its row in Offline maps): the map frames it, with no
    // place open over it, above an open track's card as a track's fit does. The move waits for the map,
    // attached again on the way back from Settings, to have a viewport; it is taken then, before the
    // move, so a rotation during the move does not move again, and one before it still moves.
    val trackOpen by rememberUpdatedState(tracks.track)
    LaunchedEffect(offline, mapState) {
        offline?.areaToShow?.filterNotNull()?.collectLatest { area ->
            links.onClosePlace()
            tapped = null
            val size = snapshotFlow { mapState.viewport?.size }.filterNotNull().first()
            offline.areaShown()
            val openTrack = trackOpen
            val padding =
                if (openTrack != null) {
                    trackFitPadding(size, trackCardCover(openTrack.openedAt, snapshotFlow { CardLaidOut(trackCardPlacedFor, cardCover) }))
                } else {
                    areaFitPadding(size)
                }
            moves.toFit(
                BoundingBox(west = area.west, south = area.south, east = area.east, north = area.north),
                CameraFit(fitPadding = padding),
            )
        }
    }
    SideEffect { pickingAreaState.value = areaPicker != null || foraging.pickingFind }
    // Updated for the MapInteractions callback, which is remembered across recompositions.
    val currentShown by rememberUpdatedState(shown)
    val currentRouteUri by rememberUpdatedState(directionsState?.placeUri)
    // An update offered on the map: the chip's swipe puts it away until the app starts again.
    var updateDismissed by rememberSaveable { mutableLongStateOf(0L) }
    val update =
        updateNotice(
            updates.prompt,
            dismissedVersion = updateDismissed,
            onShown = updates.onPromptShown,
            onInstall = updates.onInstall,
            onDismiss = { updateDismissed = it },
        )
    val haptics = LocalHapticFeedback.current
    // Guidance follows the user and a picker has the map: neither leaves the map to a track.
    val mapTaken = guidance != null || areaPicker != null || foraging.pickingFind
    // A track opened from a file: the map fits it once per opening, above its card, and search and the
    // open place (tapped, picked or a link's) close so the card shows. Saved, as for a link's place, so
    // returning from Settings or recreating the activity keeps where the user has moved the map since.
    // The fit waits (a frame or two) for this opening's card to be laid out, so it fits above the card
    // as tall as it is at the phone's font size; a card that does not show in time gets the fit for one
    // at the usual size. While guidance or the area picker has the map, all of it waits for the map to
    // be free (trackFit): closing the place guidance leads to would end the guidance.
    var trackFittedAt by rememberSaveable { mutableLongStateOf(0L) }
    LaunchedEffect(tracks.track?.openedAt, mapTaken) {
        val fit = trackFit(tracks.track?.openedAt, trackFittedAt, mapTaken)
        trackFittedAt = fit.fittedAt
        val opened = tracks.track?.takeIf { fit.now } ?: return@LaunchedEffect
        search?.controller?.close()
        links.onClosePlace()
        tapped = null
        // Counted as fitted already: a rotation in these frames leaves the map where it is, as a pick's
        // move cut short does.
        val cover = trackCardCover(opened.openedAt, snapshotFlow { CardLaidOut(trackCardPlacedFor, cardCover) })
        moves.toFit(trackBounds(opened.track), CameraFit(fitPadding = trackFitPadding(mapState.viewport?.size, cover)))
    }
    // A link from another app opened while the fit waits takes the map instead (fittedAtAfterOpening):
    // it would end guidance, and the waiting fit would then close it again. Each open, show or close of
    // a link's place grows the generation.
    val openings = linkedPlace.generation
    var openingsSeen by remember { mutableStateOf(openings) }
    LaunchedEffect(openings) {
        if (openings == openingsSeen) return@LaunchedEffect
        openingsSeen = openings
        // Runs in the same composition where `shown` changes, while `mapTaken` is still true in this
        // frame: `directions.close()` (above) updates `directionsState` for the next composition, so
        // `trackFittedAt` is marked before the fit effect above sees `mapTaken = false`.
        trackFittedAt = fittedAtAfterOpening(tracks.track?.openedAt, trackFittedAt, mapTaken)
    }
    val collectionSlot =
        rememberCollectionMapUi(
            config = writes.collectionMap,
            own = own,
            shown = collectionData,
            findOverturePlace = places?.findOverturePlace,
            searchOpen = searchOpen,
            linkedPlaceOpening = linkedPlace.opening || (place != null && !place.viewOnly),
            linkedPlaceGeneration = linkedPlace.generation,
            latestLinkedPlaceGeneration = { currentLinkedPlace.generation },
            trackOpenedAt = tracks.track?.openedAt,
            mapTaken = mapTaken,
            hasPlacePage = placePage != null || selected != null || linkedPlace.opening || (place != null && !place.viewOnly),
            onPrepareFit = {
                links.onClosePlace()
                tapped = null
                foraging.closeSheets()
            },
            openTapped = ::openTapped,
            openLinkedPlace = links.onOpenPlace,
            showLinkedPlace = links.onShowPlace,
            onPinSelect = { handler -> onCollectionPinSelect.value = handler },
            mapState = mapState,
            moves = moves,
            latestRoomTop = {
                uncoveredMap
                    ?.takeIf { shown == null && it.first == collectionData?.list?.uri }
                    ?.second
                    ?.top ?: 0.dp
            },
        )
    val trackSlot =
        rememberOpenTrackUi(
            track = tracks.track,
            onCloseTrack = tracks.onClose,
            onShareTrack = tracks.onShare,
            trackSaved = tracks.saved,
            onSaveTrack = tracks.onSave,
            placeOpen = placePage != null || selected != null || linkedPlace.opening || (place != null && !place.viewOnly),
            searchOpen = searchOpen,
            mapTaken = mapTaken,
            hasPlacePage = placePage != null,
            trackMark = trackMark,
            onTrackMarkChange = { trackMark = it },
            onCardPlacedFor = { trackCardPlacedFor = it },
            cardCover = { cardCover },
            startDirections = startDirections,
            openTapped = ::openTapped,
            mapState = mapState,
            moves = moves,
        )

    val satellite = rememberSatelliteImageryState(mapState, servers, detailLayers.typeTiles.value, satelliteWindow)
    val mapCredits =
        mapCreditsOf(
            style = (fallback.current ?: sources.first()).attribution,
            layers = detailLayers.creditLayers(satellite.credits) + foraging.credits,
            wheelchair = detailLayers.wheelchairPlaces.value != null,
            openStreetMap = detailLayers.creditOsm || foraging.forestsState.value != null,
        )
    // A download from the chip that does not fit says so here, as on Offline maps.
    regions.regions?.let { RegionMessages(it.messages, snackbarHostState) }
    val regionsUi =
        regions.regions?.let {
            mapRegionsUi(
                it,
                mapState,
                rest,
                { at -> rest = at },
                areas,
                regions.offlineMode,
                connected,
                regions.wifiOnly,
                regions.onOfflineModeChange,
                regions.onOpenOfflineMaps,
            )
        }
    MapScreen(
        regions = regionsUi,
        attribution = mapCredits,
        mapUnavailable = styleRetry.unavailable,
        onRetryMap = styleRetry::retryNow,
        onMyLocation = myLocation,
        onOpenYou = onOpenYou,
        you = you,
        updateReady = updates.ready,
        missing = health.missing,
        onTryAgain = health.onTryAgain,
        retrying = health.retrying,
        pinakesFallback = layerState?.fallback,
        foragingCell = foraging.selectedForaging,
        foragingForest = foraging.selectedForest,
        foragingForestSummary = foraging.forestSummary,
        foragingFind = foraging.selectedFind,
        foragingCellFinds = foraging.cellFinds,
        foragingFindsUnreachable = foraging.findsUnreachable,
        onRetryForagingFinds = foraging.retryFinds,
        onShareForagingFind = {
            foraging.startSharePicker(locationState.lastLocation?.position, mapState.cameraPosition.center, mapState.cameraPosition.zoom) {
                target,
                zoom,
                ->
                scope.launch { moves.toPlace(target, zoom = zoom) }
            }
        },
        foragingPicker =
            pickedForagingCell?.let { cell ->
                ForagingGridPickerUi(
                    cell = cell,
                    region = foraging.regions[cell.parentCell],
                    mushroomPickingBans = mushroomPickingBans,
                    onShareHere = {
                        foraging.finishPicker()
                        openMapPlace(cell.toPlaceRef())
                    },
                    onCancel = foraging.cancelPicker,
                )
            },
        onOpenForagingPlace = { ref ->
            foraging.closeSheets()
            openTapped(ref)
        },
        foragingRegion = foraging.activeCell?.let { foraging.regions[it] },
        mushroomPickingBans = mushroomPickingBans,
        onOpenMushroomPickingBans = onOpenMushroomPickingBans,
        foragingCredits = servers[Service.OpenMeteo].flatMap { it.attribution }.distinct(),
        onCloseForagingCell = foraging.closeSheets,
        imageryNote = NO_SHARPER_IMAGERY_TEXT.takeIf { satellite.noSharperImagery },
        update = update,
        snackbarHostState = snackbarHostState,
        search = mapSearch,
        placePage = placePage,
        areaPicker = areaPicker,
        onUncoveredMap = { room ->
            uncoveredMap = room?.let { r -> (shown?.place?.uri ?: collectionData?.list?.uri)?.let { it to r } }
        },
        onSheetAtTop = { sheetAtTop = it },
        onCardCover = { cardCover = it },
        guidance = guidance,
        startSearch = startSearch,
        routePickPrompt =
            pickingMapEnd?.let { choice ->
                RoutePickPrompt(
                    title = "Tap a place or hold to drop a pin",
                    onBack = {
                        startController?.startEditing()
                        choosingEnd = choice
                        pickingMapEnd = null
                    },
                )
            },
        chrome = chrome,
        mapDataShown = mapDataShown,
        mapData =
            MapDataUi(
                map = mapCredits,
                search = searchState?.takeIf { it.mode == SearchMode.Results }?.let { searchCredits(servers, it) }.orEmpty(),
                routing =
                    when {
                        foundRoute != null -> routeCredits(servers, foundRoute.server)
                        foundTransit != null -> transitCredits(servers, foundTransit.plan.server, foundTransit.plan.enrichedBySwiss)
                        else -> emptyList()
                    },
            ),
        controls = mapControlsUi(connected, snackbarHostState, scope, zoomButtons, moves, mapState),
        layers = detailLayers.layersUi,
        track = trackSlot,
        collection = collectionSlot,
    ) {
        MaplibreMap(
            state = mapState,
            interactions =
                remember(mapState, places) {
                    MapInteractions {
                        callbacks {
                            click {
                                onUnhandled { event ->
                                    if (places != null && !mapTapBlocked(transitGuiding, pickingArea)) {
                                        // Only highlights whose base style source is drawn count on a tap.
                                        val highlighted = poiTiles.drawnHighlights(pubkyPlaces)
                                        val coverage = !guiding && detailLayers.photoTiles.value != null && onMapRoutePick == null
                                        scope.launch {
                                            // A place at the tap opens; else street view's coverage opens street view there;
                                            // a tap on neither closes an open place sheet (outside route planning) or does nothing.
                                            when (
                                                val tap =
                                                    mapTapAt(
                                                        coverage,
                                                        placeAt = { mapState.tappedAt(event.screenOffset, highlighted) },
                                                        streetAt = { mapState.streetViewAt(event.screenOffset) },
                                                    )
                                            ) {
                                                is MapTap.Place -> {
                                                    openTapped(tap.place)
                                                }

                                                is MapTap.Street -> {
                                                    openStreetView(tap.start)
                                                }

                                                MapTap.Empty -> {
                                                    if (guiding) {
                                                        guidedTappedPlace = null
                                                    } else {
                                                        val mapPick = onMapRoutePick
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
                                    if (places == null || mapTapBlocked(transitGuiding, pickingArea) ||
                                        at == null
                                    ) {
                                        return@onEvent ClickResult.Pass
                                    }
                                    haptics.performHapticFeedback(HapticFeedbackType.LongPress)
                                    openTapped(droppedPin(at.latitude, at.longitude))
                                    ClickResult.Consume
                                }
                            }
                        }
                    }
                },
        ) {
            // No overlay of the library's own: its default draws MapLibre's logo and an attribution line,
            // where the app shows its credits chip; the scale bar and the compass are in MapScreen.
        }
    }
}

/**
 * The area picker on the live map while [offline] asks for an area: the frame's area is measured
 * whenever the camera rests (and unknown while it moves, so Download never takes an area the frame
 * has left), the phone's free space is read as it opens, back closes the picker, Download starts the
 * download in [styleUrls], named after the town the map labels in the frame.
 */
@Composable
private fun rememberAreaPicker(
    offline: OfflineMaps,
    mapState: MapState,
    styleUrls: List<String>,
    onDownloadStarted: () -> Unit,
): AreaPickerUi? {
    val scope = rememberCoroutineScope()
    val picking by offline.picking.collectAsStateWithLifecycle()
    SystemBack(enabled = picking) { offline.stopPicking() }
    if (!picking) return null
    var frame by remember { mutableStateOf<DpRect?>(null) }
    // Download was tapped and the labels are being read: a second tap starts nothing.
    var naming by remember { mutableStateOf(false) }
    // Read once each time the picker opens.
    val freeBytes by produceState<Long?>(null, offline) { value = offline.freeBytes() }
    val area by produceState<AreaBounds?>(null, mapState) {
        // The viewport changes with every camera move and arrives once the map (attached again on
        // the way back from Settings) can convert screen points.
        snapshotFlow { if (mapState.isCameraMoving) null else mapState.viewport?.let { it to frame } }
            .collect { resting -> value = resting?.second?.let { mapState.areaIn(it) } }
    }
    return AreaPickerUi(
        fits = area?.let { fitsInOneDownload(it) },
        frame = frame,
        onFrame = { frame = it },
        freeBytes = freeBytes,
        onDownload = {
            val bounds = area?.takeIf { fitsInOneDownload(it) }
            val shownFrame = frame
            if (bounds != null && shownFrame != null && !naming) {
                naming = true
                scope.launch {
                    try {
                        // The labels the map draws now, read before the picker closes.
                        val place = mapState.placeNameIn(shownFrame)
                        // Back or Cancel while they were read: the pick is over, nothing downloads.
                        if (!offline.picking.value) return@launch
                        offline.download(bounds, styleUrls, place = place)
                        onDownloadStarted()
                    } finally {
                        naming = false
                    }
                }
            }
        },
        onCancel = offline::stopPicking,
    )
}

/**
 * The name of the most important town the map labels in [frame] ([areaPlaceName]), counting only
 * places whose point is in the frame; null without one.
 */
private suspend fun MapState.placeNameIn(frame: DpRect): String? {
    val layers =
        style.layers
            .filter { it.sourceLayer in PlaceLabelSourceLayers }
            .map { it.id }
            .toSet()
    if (layers.isEmpty()) return null
    val features =
        try {
            queryRenderedFeatures(frame, layers)
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A map that cannot answer (its style changing) names the area after its centre.
            return null
        }
    val centreX = (frame.left + frame.right) / 2
    val centreY = (frame.top + frame.bottom) / 2
    val labels =
        features.mapNotNull { feature ->
            val at = (feature.geometry as? Point)?.coordinates?.let { screenLocationFromPosition(it) }
            // A label that only reaches into the frame is of a place outside the area.
            if (at != null && (at.x < frame.left || at.x > frame.right || at.y < frame.top || at.y > frame.bottom)) return@mapNotNull null
            PlaceLabel(
                properties = feature.properties.strings(),
                distance = at?.let { hypot((it.x - centreX).value, (it.y - centreY).value).toDouble() } ?: Double.MAX_VALUE,
            )
        }
    return areaPlaceName(labels)
}

/** The box around the map under [frame]; null while the map cannot tell. */
private fun MapState.areaIn(frame: DpRect): AreaBounds? =
    runCatching<AreaBounds?> {
        val corners =
            listOf(
                DpOffset(frame.left, frame.top),
                DpOffset(frame.right, frame.top),
                DpOffset(frame.left, frame.bottom),
                DpOffset(frame.right, frame.bottom),
            ).map { positionFromScreenLocation(it) ?: return null }
        AreaBounds(
            west = corners.minOf { it.longitude },
            south = corners.minOf { it.latitude },
            east = corners.maxOf { it.longitude },
            north = corners.maxOf { it.latitude },
        )
    }.getOrNull()

/**
 * Search on the live map: asks around the map's centre, fits the map to the results of a search
 * (MapRoute moves it to a picked one), and takes the back action while search is open.
 */
@Composable
private fun rememberMapSearch(
    search: SearchServices,
    state: SearchState,
    recents: List<RecentSearch>,
    mapState: MapState,
    moves: CameraMoves,
    locationState: LocationState,
    onCloseLinkedPlace: () -> Unit,
    onOpenSaved: (() -> Unit)?,
): MapSearch {
    val controller = search.controller

    SystemBack(enabled = state.mode != SearchMode.Idle) { controller.back() }

    // Search takes the bottom of the screen: a place opened from a link makes way.
    val searching = state.mode != SearchMode.Idle
    LaunchedEffect(searching) { if (searching) onCloseLinkedPlace() }
    // The results of a search: the map shows those near the area searched, once per search
    // (SearchState.resultsToFit: not again when a slower source adds results, back from a place or
    // from Settings, after the user moved the map). Keyed on the shown results, not on resultsToFit,
    // so marking the fit done does not cancel its animation.
    val shownResults = state.results.takeIf { state.mode == SearchMode.Results && state.resultsAreCurrent }
    LaunchedEffect(shownResults) {
        val results = state.resultsToFit ?: return@LaunchedEffect
        controller.resultsFitted(state.resultsQuery)
        val near = pointsToFit(results, mapState.searchArea())
        if (near.isEmpty()) return@LaunchedEffect
        // A lone result gets a small box around it, so it too lands clear of the sheet or the panel (the
        // fit padding is for this move only; camera padding would stay for every later move).
        val margin = if (near.size == 1) LONE_RESULT_MARGIN_DEGREES else 0.0
        moves.toFit(
            BoundingBox(
                west = near.minOf { it.lon } - margin,
                south = near.minOf { it.lat } - margin,
                east = near.maxOf { it.lon } + margin,
                north = near.maxOf { it.lat } + margin,
            ),
            CameraFit(fitPadding = resultsFitPadding(mapState.viewport?.size)),
        )
    }

    // A pan or zoom by the user while search is open: the results then offer "Search this area".
    // Each step of the gesture's move counts, so a fling still gliding after a tap on the offer
    // offers it again for where the map comes to rest.
    LaunchedEffect(controller, mapState) {
        snapshotFlow { mapState.cameraPosition.takeIf { mapState.isCameraMoving && mapState.cameraMoveReason == CameraMoveReason.Gesture } }
            .filterNotNull()
            .collect { controller.mapMovedByUser() }
    }

    // The places a search for a kind of place marks in the area searched, listed under its results.
    ListCategoryMarks(controller, state, mapState)

    val userLocation = locationState.lastLocation?.position?.let { GeoPoint(it.latitude, it.longitude) }
    val actions =
        remember(controller, search.recents, mapState, onOpenSaved) {
            SearchActions(
                onOpenSaved = onOpenSaved,
                onRemoveRecent = search.recents::remove,
                onStartEditing = controller::startEditing,
                onQueryChange = { controller.onQueryChange(it, mapState.searchArea()) },
                onSubmit = { controller.submit(mapState.searchArea()) },
                onSelect = controller::select,
                onSelectRecent = { controller.selectRecent(it, mapState.searchArea()) },
                onClearQuery = controller::clearQuery,
                onBack = { controller.back() },
                onSearchThisArea = { controller.searchThisArea(mapState.searchArea()) },
                onScopeChange = controller::setScope,
                onTypeFilterChange = controller::setTypeFilter,
                onToggleTagFilter = controller::toggleTagFilter,
                onKind = { controller.searchKind(it, mapState.searchArea()) },
                onEvents = { controller.searchEvents(mapState.searchArea()) },
            )
        }
    // The clock ticks only while a row tells the time: open or closed by its hours, or when an event is.
    val now =
        if (rowsTellTime(state.listed)) {
            val instant by remember { minuteClock() }.collectAsStateWithLifecycle(Clock.System.now())
            val tzVersion by PlaceTimeZones.version.collectAsStateWithLifecycle()
            PlaceClock(instant, TimeZone.currentSystemDefault(), tzVersion)
        } else {
            null
        }
    return MapSearch(state = state, recents = recents, userLocation = userLocation, actions = actions, now = now)
}

/** Under the search bar, plus a pin's height: pins stand above their points. */
private val RESULTS_FIT_TOP = 136.dp

/** About 100 m: the box a lone result is shown in, a street's worth around it. */
private const val LONE_RESULT_MARGIN_DEGREES = 0.001

/**
 * The room around fitted results: beside the panel on a wide screen, above the half-open results
 * sheet on a phone, and under the search bar on both.
 */
private fun resultsFitPadding(size: DpSize?): DpPadding =
    if (size != null && size.width >= SidePanelMinWidth) {
        DpPadding(left = sidePanelWidth(size.width) + 48.dp, top = RESULTS_FIT_TOP, right = 48.dp, bottom = 120.dp)
    } else {
        // Half the screen for the sheet, plus my location and the credits riding on its edge.
        DpPadding(left = 48.dp, top = RESULTS_FIT_TOP, right = 48.dp, bottom = (size?.height ?: 800.dp) / 2 + 120.dp)
    }

/** How long the camera must rest before the Pubky places layer asks for its area. */
private const val CAMERA_REST_MS = 400L

/** How far from a tap a point of interest still counts as tapped. */
private val TAP_SLOP = 12.dp

/** The place page open on the map, the stop its sheet opens at, and how it closes. */
private class ShownPlace(
    val place: PlaceRef,
    val initialStop: SheetStop,
    val onClose: () -> Unit,
    val provider: LinkProvider? = null,
)

/**
 * The place a tap at [offset] that no layer took opens ([tapTarget]): the nearest of the [highlighted]
 * Pubky places and the base map's points of interest (their OSM elements) at it (of the points of
 * interest, those drawn at the tap's point itself when there are any), or null. Only a highlighted node counts by its own
 * point (Pinakes' point of a way can be far from where the map draws it); a point of interest that is
 * one of the highlights opens that Pubky place.
 */
private suspend fun MapState.tappedAt(
    offset: DpOffset,
    highlighted: List<PoiHighlight>,
): PlaceRef? {
    val active =
        if (highlighted.isEmpty()) {
            emptyList()
        } else {
            val liveSources =
                highlighted
                    .asSequence()
                    .flatMap { it.sources }
                    .distinct()
                    .filter { source ->
                        try {
                            style.sources[source] as? VectorTileSourceHandle != null
                        } catch (e: CancellationException) {
                            throw e
                        } catch (_: Exception) {
                            false
                        }
                    }.toSet()
            drawnHighlights(highlighted, liveSources)
        }
    val nodes = highlightsByPoint(active) { lat, lon -> screenLocationFromPosition(Position(longitude = lon, latitude = lat)) }
    val layers =
        style.layers
            .filter { isTappablePoiLayer(it.id, it.sourceLayer) }
            .map { it.id }
            .toSet()
    val area = DpRect(offset.x - TAP_SLOP, offset.y - TAP_SLOP, offset.x + TAP_SLOP, offset.y + TAP_SLOP)
    val found =
        if (layers.isEmpty()) {
            emptyList()
        } else {
            // Those whose icon or name covers the tap's point itself, of all that touch its box: by id and
            // properties, which stay the same if the map places the labels again between both queries.
            val hits = queryRenderedFeatures(offset, layers).map { it.id to it.properties }.toSet()
            queryRenderedFeatures(area, layers).mapNotNull { feature ->
                val point = (feature.geometry as? Point)?.coordinates
                val screen = point?.let { screenLocationFromPosition(it) }
                val hit = (feature.id to feature.properties) in hits
                highlightOf(tileIdOf(feature.id), active)?.let { return@mapNotNull TapCandidate(screen, it, hit) }
                val at = point ?: positionFromScreenLocation(offset) ?: return@mapNotNull null
                tappedPlace(
                    id = feature.id?.contentOrNull?.toLongOrNull(),
                    properties = feature.properties.strings(),
                    point = mapPoint(at.latitude, at.longitude),
                )?.let { TapCandidate(screen, it, hit) }
            }
        }
    return tapTarget(offset, TAP_SLOP, nodes, found)
}

/** A tile feature's properties that are text or numbers, as text. */
internal fun JsonObject?.strings(): Map<String, String> =
    this
        ?.mapNotNull { (key, value) -> (value as? JsonPrimitive)?.contentOrNull?.let { key to it } }
        ?.toMap()
        .orEmpty()

/**
 * The place page of [shown] for the map screen: its state from [places], the sheet's stop (saved per
 * place; [onSheetMoved] when the user moves the sheet), the clock, and its actions. Null when no place is open.
 */
@Composable
private fun rememberPlacePage(
    places: PlaceServices,
    shown: ShownPlace?,
    userLocation: GeoPoint?,
    onSharePlace: ((PlaceRef) -> Unit)?,
    openIn: OpenInApps?,
    writes: WriteController?,
    photos: PhotoInput?,
    photoLocationsPublic: Boolean,
    onWrite: (WriteTarget, WriteIntent) -> Unit,
    onSignInAgainForTypedPosts: (() -> Unit)?,
    startDirections: StartDirections?,
    directions: DirectionsUi?,
    onAddToRoute: ((PlaceRef, String, GeoPoint) -> Unit)?,
    onReportProblem: ((NoteTarget) -> Unit)?,
    onNotHere: (() -> Unit)? = null,
    onOpenStreetView: (StreetViewStart) -> Unit,
    typedPosts: Boolean,
    typedPostsGrant: TypedPostsGrant,
    opening: Boolean,
    offlineMode: Boolean,
    onSheetMoved: () -> Unit,
): PlacePageSlot? {
    val currentPlaceUri by rememberUpdatedState(shown?.place?.uri)
    val composer = rememberPlaceComposerState(shown?.place?.uri)
    LaunchedEffect(composer.open, writes) {
        if (composer.open && composer.maxPhotos == null && writes != null) {
            composer.maxPhotos = runCatching { writes.photoLimit() }.getOrNull()
        }
    }
    val launchers =
        photos?.rememberLaunchers { result ->
            if (composer.pickingPlaceUri != currentPlaceUri) return@rememberLaunchers
            composer.onPhotoResult(result)
        }
    LaunchedEffect(shown?.place) {
        val place = shown?.place
        if (place != null) places.pages.open(place) else places.pages.close()
    }
    val pageState by places.pages.state.collectAsStateWithLifecycle()
    val photoPoint = pageState?.takeIf { shown != null && it.place.uri == shown.place.uri }?.streetPhotoPoint
    LaunchedEffect(photoPoint) { places.streetPhotos?.open(photoPoint) }
    val transitStop = pageState?.takeIf { shown != null && it.place.uri == shown.place.uri }?.departureStop
    LaunchedEffect(transitStop) { places.departures?.open(transitStop) }
    val departures =
        places.departures
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val streetPhotos =
        places.streetPhotos
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val own = writes?.own?.collectAsStateWithLifecycle()?.value
    val publicWritesExplained = writes?.publicWritesExplained?.collectAsStateWithLifecycle()?.value ?: true
    val chosenStart =
        places.directions
            ?.chosenStart
            ?.collectAsStateWithLifecycle()
            ?.value
    var stop by rememberSaveable(shown?.place?.uri) { mutableStateOf(shown?.initialStop ?: SheetStop.Lowest) }
    // The directions open to the place take its sheet: at the lowest stop when they open, so the map
    // shows the route; the place's own stop is back when they close.
    val route = directions?.takeIf { it.directions.placeUri == shown?.place?.uri }
    var routeStop by rememberSaveable(shown?.place?.uri, route?.directions?.opening) { mutableStateOf(SheetStop.Lowest) }
    var transitOpenedHalf by rememberSaveable(shown?.place?.uri, route?.directions?.opening) { mutableStateOf(false) }
    val isTransitMode = route?.directions?.mode == TravelMode.Transit
    val hasTransitResult = route?.directions?.status is RouteStatus.TransitFound
    LaunchedEffect(isTransitMode, hasTransitResult) {
        if (isTransitMode && hasTransitResult && !transitOpenedHalf) {
            transitOpenedHalf = true
            if (routeStop == SheetStop.Lowest) routeStop = SheetStop.Half
        } else if (!isTransitMode) {
            transitOpenedHalf = false
        }
    }
    val now by remember { minuteClock() }.collectAsStateWithLifecycle(Clock.System.now())
    val tzVersion by PlaceTimeZones.version.collectAsStateWithLifecycle()
    // The phone's sheet is on the screen: Back slides it out first, and the place closes once it is off.
    var sheetShown by remember { mutableStateOf(false) }
    val pendingInlineTag = writes?.inlineTagRequested?.collectAsStateWithLifecycle()?.value
    var inlineTagTrigger by rememberSaveable(shown?.place?.uri) { mutableIntStateOf(0) }
    val matchingInlineTag =
        if (shown != null && pendingInlineTag != null && writes.normalize(pendingInlineTag) == writes.normalize(shown.place.uri)) {
            pendingInlineTag
        } else {
            null
        }
    LaunchedEffect(matchingInlineTag, shown?.place?.uri) {
        if (matchingInlineTag != null) {
            if (route == null && stop != SheetStop.Full) stop = SheetStop.Full
            writes?.clearInlineTagRequest(matchingInlineTag)
            inlineTagTrigger++
        }
    }
    val pendingComposer = writes?.composerRequested?.collectAsStateWithLifecycle()?.value
    val matchingComposer =
        if (shown != null && pendingComposer != null && writes.normalize(pendingComposer) == writes.normalize(shown.place.uri)) {
            pendingComposer
        } else {
            null
        }
    LaunchedEffect(matchingComposer, shown?.place?.uri) {
        if (matchingComposer != null) {
            writes?.clearComposerRequest(matchingComposer)
            composer.open()
        }
    }
    LaunchedEffect(route != null) {
        if (route != null) composer.close()
    }
    if (shown == null) {
        if (!opening) return null
        // A link still being read: the sheet the place then fills, with grey bars for now.
        val zone = TimeZone.currentSystemDefault()
        val context =
            PlacePageContext(
                now = PlaceClock(now, zone, tzVersion).at(null),
                nowMillis = now.toEpochMilliseconds(),
                timeZone = zone,
                language = Locale.current.language,
                distance = null,
                zonesVersion = tzVersion,
            )
        val actions =
            PlacePageActions(onClose = {}, onShare = null, openIn = emptyList(), onOpenIn = {}, onOpenLink = {}, onLoadMorePosts = {})
        return placePageSlot(null, context, actions, SheetStop.Lowest, onStopChange = {
        }, onClosed = {}, onSheetShown = { sheetShown = it }, onDragStart = {})
    }
    SystemBack { if (sheetShown) stop = SheetStop.Hidden else shown.onClose() }
    // Composed after the place's Back: Back leaves route planning (trip run -> trip page -> trips -> place).
    if (route != null) SystemBack { route.onClose() }
    val transitFound = route?.directions?.status as? RouteStatus.TransitFound
    if (transitFound?.tripPageOpen == true) SystemBack { route.onCloseTransitTrip() }
    if (transitFound?.tripRun != null) SystemBack { route.onCloseTransitRun() }
    val page = pageState?.takeIf { it.place.uri == shown.place.uri } ?: PlacePageState(shown.place)
    // A start chosen before the page's card came is named as the card names the place.
    // Only from a card: a page opened offline later, named by its link, does not undo the name.
    val cardName = page.card?.name
    LaunchedEffect(chosenStart, cardName) { if (cardName != null) places.directions?.renameStart(page.place.uri, cardName) }
    // Built once per place and point (it asks the core and the package manager), not per recomposition.
    val openInPlace = page.place.copy(point = page.place.point ?: page.card?.point)
    val openInActions =
        remember(openIn, openInPlace.uri, openInPlace.point, openInPlace.name) { openIn?.actions?.invoke(openInPlace).orEmpty() }
    val zone = TimeZone.currentSystemDefault()
    val context =
        PlacePageContext(
            // Opening hours are the place's own times: judged at its local time, not the phone's.
            now = PlaceClock(now, zone, tzVersion).at(shown.place.point ?: page.card?.point),
            nowMillis = now.toEpochMilliseconds(),
            timeZone = zone,
            language = Locale.current.language,
            distance = distanceText(userLocation, shown.place.point ?: page.card?.point, currentDistanceUnit),
            provider = shown.provider,
            zonesVersion = tzVersion,
        )
    val canWrite = shown.place.hasPubkyUri
    if (writes != null && own != null && canWrite) RememberOwnPlace(page, own, writes)
    val typedUi = rememberTypedPlace(places.typed?.takeIf { typedPosts && canWrite }, page, writes, own, context.nowMillis, typedPostsGrant)
    val actions =
        PlacePageActions(
            onClose = shown.onClose,
            onShare = onSharePlace?.let { share -> { share(shown.place) } },
            openIn = openInActions,
            onOpenIn = { openIn?.open?.invoke(it) },
            onOpenLink = rememberSafeLinkOpener(),
            onLoadMorePosts = places.pages::loadMorePosts,
            writes =
                if (writes != null &&
                    own != null &&
                    canWrite
                ) {
                    placeWriteActions(page, own, writes, onWrite, typedPosts) { composer.open() }
                } else {
                    null
                },
            onDirections =
                startDirections?.let { start -> directionsAction(start, shown.place, page.place.point ?: page.card?.point) },
            onAddStop =
                if (route == null) {
                    (page.place.point ?: page.card?.point)?.let { point ->
                        onAddToRoute?.let { add -> { add(shown.place, page.title, point) } }
                    }
                } else {
                    null
                },
            directions = route,
            onReportProblem = page.noteTarget?.let { target -> onReportProblem?.let { open -> { open(target) } } },
            onNotHere = onNotHere,
            routeStart = routeStartChoice(places.directions.takeIf { startDirections != null }, chosenStart, page),
            streetPhotos = streetPhotos?.takeIf { it.point == page.streetPhotoPoint }?.photos.orEmpty(),
            onOpenStreetPhoto = { photo -> onOpenStreetView(StreetViewStart.AtPhoto(photo, streetPhotos?.point)) },
            departures = departures?.takeIf { it.stop == page.departureStop },
            typed = typedUi,
            onWebsitePreviewVisible = places.pages::loadWebsitePreview,
            offlineMode = offlineMode,
            lookUpSites = openIn?.lookUpSites ?: LookUpSite.entries.toSet(),
        )
    val activeDraft = composer.activeDraft()
    return placePageSlot(
        page,
        context,
        actions,
        if (route != null) routeStop else stop,
        onStopChange = {
            if (route != null) routeStop = it else stop = it
            onSheetMoved()
        },
        onClosed = shown.onClose,
        onSheetShown = { sheetShown = it },
        onDragStart = onSheetMoved,
        inlineTagTrigger = inlineTagTrigger,
        bar = route?.let { ui -> { modifier -> RoutePanel(ui, page.title, modifier) } },
        composerOpen = canWrite && composer.open && route == null,
        composer =
            writes?.takeIf { canWrite }?.let { controller ->
                { snackbars ->
                    val visible = composer.open && route == null
                    PlaceComposerSheet(
                        visible = visible,
                        placeName = page.title,
                        draft = activeDraft,
                        onTextChange = composer::updateText,
                        onRatingChange = composer::updateRating,
                        onChoosePhotos =
                            launchers?.let { l ->
                                {
                                    if (!composer.posting) {
                                        composer.pickingPlaceUri = page.place.uri
                                        val remaining = composer.maxPhotos?.let { (it - activeDraft.photos.size).coerceAtLeast(0) }
                                        l.choose(photoLocationsPublic, remaining)
                                    }
                                }
                            },
                        onTakePhoto =
                            launchers?.take?.let { take ->
                                {
                                    if (!composer.posting) {
                                        composer.pickingPlaceUri = page.place.uri
                                        take(photoLocationsPublic)
                                    }
                                }
                            },
                        onRemovePhoto = composer::removePhoto,
                        onAltChange = composer::updateAlt,
                        onPost = {
                            composer.submit(
                                target = page.writeTarget,
                                targetUri = page.place.uri,
                                typedPosts = typedPosts,
                                grant = typedPostsGrant,
                                visible = visible,
                                compose = controller::compose,
                            )
                        },
                        onClose = composer::close,
                        typedPosts = typedPosts,
                        grant = typedPostsGrant,
                        maxPhotos = composer.maxPhotos,
                        onSignInAgain = onSignInAgainForTypedPosts,
                        publicExplained = publicWritesExplained,
                        snackbars = snackbars,
                    )
                }
            },
    )
}

/**
 * The place page's slot in the map screen: the sheet on a phone, the panel on a wide screen. One for a
 * link still being read ([page] null) and for its place, so the sheet that opens for the link is the
 * one the place then fills. [onSheetShown] hears whether the phone's sheet is on the screen. [bar] is
 * the route panel of the place's open directions.
 */
private fun placePageSlot(
    page: PlacePageState?,
    context: PlacePageContext,
    actions: PlacePageActions,
    stop: SheetStop,
    onStopChange: (SheetStop) -> Unit,
    onClosed: () -> Unit,
    onSheetShown: (Boolean) -> Unit,
    onDragStart: () -> Unit,
    inlineTagTrigger: Int = 0,
    bar: (@Composable (Modifier) -> Unit)? = null,
    composerOpen: Boolean = false,
    composer: (@Composable (@Composable () -> Unit) -> Unit)? = null,
): PlacePageSlot =
    PlacePageSlot(
        full = stop == SheetStop.Full,
        sheet = { frame ->
            DisposableEffect(Unit) {
                onSheetShown(true)
                onDispose { onSheetShown(false) }
            }
            PlaceSheet(
                page,
                context,
                actions,
                stop,
                onStopChange,
                frame,
                onClosed = onClosed,
                onDragStart = onDragStart,
                inlineTagTrigger = inlineTagTrigger,
            )
        },
        panel = { modifier -> PlacePanel(page, context, actions, modifier, inlineTagTrigger = inlineTagTrigger) },
        bar = bar,
        composerOpen = composerOpen,
        composer = composer,
    )

/**
 * Where the page's place is, kept with a save for its pin on the map: the place's own point (not a map
 * view or a search centre), else its Pinakes card's.
 */
internal val PlacePageState.placePoint: GeoPoint? get() = place.point?.takeIf { place.pinned } ?: card?.point

/**
 * Where Panoramax is asked for street-level photos of the page's place: its own point, once the page
 * knows it (a link's may come with its card). Not for a point of the user's own (a dropped pin, typed
 * coordinates, such a point bookmarked as home): those are asked of no server.
 */
internal val PlacePageState.streetPhotoPoint: GeoPoint? get() = placePoint.takeUnless { place.source == PlaceSource.Coordinates }

/**
 * The public transport stop whose departures the page shows: a place the card, the map or search names
 * a stop ([isTransitStop]), with its own point. Not for a point of the user's own, which is asked
 * of no server.
 */
internal val PlacePageState.departureStop: TransitStop?
    get() {
        if (place.source == PlaceSource.Coordinates) return null
        val point = placePoint ?: return null
        val cardTypes = card?.typePath.orEmpty().ifEmpty { listOfNotNull(card?.type) }
        if (!isTransitStop(card?.category, cardTypes, place.category)) return null
        return TransitStop(card?.name ?: place.name, point, stopKindOf(card?.category, cardTypes, place.category))
    }

/**
 * What a note about the page's place is about: its own point (none without one), its name and OSM
 * element. A point of its own (typed coordinates, a dropped pin, one saved from its page) goes without
 * a name: that is the user's own label, not the map's, and the note is public. Overture places never
 * write back to OpenStreetMap, so they have no note target.
 */
internal val PlacePageState.noteTarget: NoteTarget?
    get() {
        if (place.source == PlaceSource.Overture) return null
        return placePoint?.let { point ->
            NoteTarget(point, (card?.name ?: place.name).takeUnless { place.source == PlaceSource.Coordinates }, place.osm)
        }
    }

/**
 * The page's place as the user's writes name it: its link, its name, where it is, whether it is a point
 * of its own, what and where it is in words.
 */
internal val PlacePageState.writeTarget: WriteTarget
    get() =
        WriteTarget(
            place.uri,
            card?.name ?: place.name,
            placePoint,
            pointPage = place.source == PlaceSource.Coordinates,
            summary = summary,
            summaryPartial = summaryPartial,
        )

/** Every link of [page]'s place, spelled as the core stores places: the keys of the user's own data about it. */
private fun ownLinks(
    page: PlacePageState,
    writes: WriteController,
): Set<String> = PlacePageController.placeLinks(page.place, page.card).map(writes::normalize).toSet()

/**
 * A place the user saved, tagged or listed keeps the name, point and summary its page shows, when the
 * phone has none for it ([WriteController.remember] decides; the first one kept stays, a summary taken
 * without Pinakes only until a full one comes); asked again when the page or the user's entries for it
 * change, so a page with no name or summary before its card loads keeps the card's.
 */
@Composable
private fun RememberOwnPlace(
    page: PlacePageState,
    own: OwnData,
    writes: WriteController,
) {
    val target = page.writeTarget
    val links = ownLinks(page, writes)
    val mine = own.forPlace(links)
    LaunchedEffect(writes, target, links, mine.saved, mine.tags, mine.lists) { writes.remember(target, links) }
}

/**
 * The open place's typed posts (experimental) from [typed] (null while their switch is off, then no
 * read starts): the app index is read again when stale, and the Experimental Nexus list is asked for
 * the place's links; closed with the page.
 */
@Composable
private fun rememberTypedPlace(
    typed: TypedServices?,
    page: PlacePageState,
    writes: WriteController?,
    own: OwnData?,
    nowMillis: Long,
    grant: TypedPostsGrant,
): TypedPlaceUi? {
    val normalize: (String) -> String = { link -> writes?.normalize(link) ?: link }
    // In the controller's order, the place's own link first: Nexus is asked about the first three.
    val linkList =
        remember(page.place, page.card, writes) {
            PlacePageController.placeLinks(page.place, page.card).map(normalize).distinct()
        }
    val asked = remember(linkList) { linkList.take(MAX_TYPED_LINKS) }
    val index =
        typed
            ?.index
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val nexus =
        typed
            ?.place
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    // Closed with the page or the switch; asked again only when the links asked change, not when the
    // card adds links Nexus is not asked about.
    DisposableEffect(typed) { onDispose { typed?.place?.close() } }
    LaunchedEffect(typed, asked) {
        typed?.index?.refresh()
        typed?.place?.open(asked, known = index?.posts.orEmpty().mapTo(HashSet()) { it.uri })
    }
    if (typed == null) return null
    val viewer = own?.viewer
    val target = page.writeTarget
    val links = remember(linkList) { linkList.toSet() }
    val ownHere = own?.forPlace(links)?.typedPosts.orEmpty()
    val deleted = own?.deletedTypedPosts.orEmpty()
    return remember(links, index?.posts, ownHere, deleted, nexus, viewer, nowMillis, target, grant) {
        typedPlaceUi(
            links = links,
            normalize = normalize,
            index = index?.posts.orEmpty(),
            own = ownHere,
            deleted = deleted,
            nexus = nexus,
            viewer = viewer,
            now = nowMillis,
            // Hidden at once through the outbox's deletes; the kept index forgets it once it is deleted.
            canDelete = grant != TypedPostsGrant.NotAllowed,
            onDelete = { uri -> writes?.deleteTypedPost(target, uri) },
        )
    }
}

/** How many of a place's links the Experimental Nexus is asked about. */
private const val MAX_TYPED_LINKS = 3

/** The place page's writes: what the user has about [page]'s place (by every link of it) and what they can do. */
internal fun placeWriteActions(
    page: PlacePageState,
    own: OwnData,
    writes: WriteController,
    onWrite: (WriteTarget, WriteIntent) -> Unit,
    typedPosts: Boolean = false,
    onOpenComposer: () -> Unit = {},
): PlaceWriteActions {
    val links = ownLinks(page, writes)
    val ownPlace = own.forPlace(links)
    val target = page.writeTarget
    val signInToTag = writes.needsSignIn(WriteIntent.Tag)

    fun open(intent: WriteIntent) = if (writes.needsSignIn(intent)) writes.signInFirst(target, intent) else onWrite(target, intent)

    fun openComposer(intent: WriteIntent) = if (writes.needsSignIn(intent)) writes.signInFirst(target, intent) else onOpenComposer()
    return PlaceWriteActions(
        own = ownPlace,
        viewer = own.viewer,
        onToggleSave = {
            when {
                ownPlace.isSaved -> writes.unsave(target, links)
                writes.needsSignIn(WriteIntent.Save) -> writes.signInFirst(target, WriteIntent.Save)
                else -> writes.save(target)
            }
        },
        onTag = { if (signInToTag) writes.signInFirst(target, WriteIntent.Tag) },
        signInToTag = signInToTag,
        onToggleTag = { label ->
            when {
                writes.needsSignIn(WriteIntent.Tag) -> {
                    writes.signInFirst(target, WriteIntent.Tag, tagLabel = label)
                }

                ownPlace.labels?.contains(label) == true || (ownPlace.labels == null && page.tags.any { it.label == label && it.mine }) -> {
                    writes.untag(target, links, label)
                }

                else -> {
                    writes.tag(target, label)
                }
            }
        },
        onPost = { openComposer(WriteIntent.Post) },
        onPhoto = { openComposer(WriteIntent.Photo) },
        onAddToList = { open(WriteIntent.AddToList) },
        waiting = own.offline,
        busy = own.busy,
        onTypedPost = if (typedPosts) ({ open(WriteIntent.TypedPost) }) else null,
    )
}

/** A phone screen's half diagonal in dp, for a map whose size is not known yet. */
private const val FALLBACK_HALF_DIAGONAL_DP = 500.0

/** The equator's length in metres over a 512 px tile: metres per dp at zoom 0 and latitude 0. */
private const val METERS_PER_DP_AT_ZOOM_0 = 40_075_016.686 / 512

/** The area of the map on screen, for search. */
internal fun MapState.searchArea(): SearchArea {
    val camera = cameraPosition
    val centre = GeoPoint(camera.center.latitude.coerceIn(-90.0, 90.0), camera.center.longitude.coerceIn(-180.0, 180.0))
    val viewport = viewport
    val halfDiagonal =
        if (viewport != null && viewport.metersPerDpAtCenter > 0) {
            val size = viewport.size
            viewport.metersPerDpAtCenter * hypot(size.width.value.toDouble(), size.height.value.toDouble()) / 2
        } else {
            METERS_PER_DP_AT_ZOOM_0 * cos(centre.lat * PI / 180) / 2.0.pow(camera.zoom) * FALLBACK_HALF_DIAGONAL_DP
        }
    val view = viewport?.visibleBounds?.let { viewBox(it.west, it.south, it.east, it.north) }
    return SearchArea(centre = centre, zoom = camera.zoom, halfDiagonalMeters = halfDiagonal, view = view)
}

/** Shows [message], replacing the snackbar on screen instead of queueing behind it. */
internal suspend fun SnackbarHostState.showOnly(
    message: String,
    actionLabel: String? = null,
): SnackbarResult {
    makeRoom()
    return showSnackbar(message = message, actionLabel = actionLabel, duration = SnackbarDuration.Long)
}

/**
 * What the my-location button does: ask for the location permission only now, then move the map to
 * the user's position as soon as it is known. Says what is wrong when the permission is refused for
 * good or location is turned off. A pending request ends when the user moves the map.
 */
@Composable
private fun rememberMyLocationAction(
    locationState: LocationState,
    mapState: MapState,
    moves: CameraMoves,
    snackbarHostState: SnackbarHostState,
): () -> Unit {
    val scope = rememberCoroutineScope()
    val settings = rememberSystemSettingsLauncher()
    var centerOnNextFix by remember { mutableStateOf(false) }

    fun moveTo(location: LocationMeasurement) {
        scope.launch {
            moves.toUser(location.position, max(mapState.cameraPosition.zoom, MY_LOCATION_ZOOM))
        }
    }

    fun explainPermissionOff() {
        scope.launch {
            val result =
                snackbarHostState.showOnly(
                    message = "Location access is off for Pubky Maps.",
                    // What the tap is for, as the route sheet's "Allow location": not the page it opens.
                    actionLabel = if (settings.canOpenApplicationSettings) "Allow" else null,
                )
            if (result == SnackbarResult.ActionPerformed) settings.openApplicationSettings()
        }
    }

    fun explainLocationOff() {
        scope.launch {
            val result =
                snackbarHostState.showOnly(
                    message = "Location is off on this phone.",
                    actionLabel = if (settings.canOpenLocationServicesSettings) "Turn on" else null,
                )
            if (result == SnackbarResult.ActionPerformed) settings.openLocationServicesSettings()
        }
    }

    LaunchedEffect(locationState) {
        snapshotFlow { locationState.lastLocation }
            .filterNotNull()
            .collect { location ->
                if (centerOnNextFix) {
                    centerOnNextFix = false
                    moveTo(location)
                }
            }
    }
    LaunchedEffect(locationState) {
        snapshotFlow { locationState.permission }
            .collect { permission ->
                if (permission is LocationPermission.NotGranted && centerOnNextFix) {
                    centerOnNextFix = false
                    // Android refuses without a dialog once the user has said no for good.
                    if (permission.canRequest == false) explainPermissionOff()
                }
            }
    }
    LaunchedEffect(locationState) {
        snapshotFlow { locationState.status }
            .collect { status ->
                if (status is LocationTrackingStatus.Unavailable && centerOnNextFix) {
                    centerOnNextFix = false
                    explainLocationOff()
                }
            }
    }
    LaunchedEffect(mapState) {
        snapshotFlow { mapState.cameraMoveReason }
            .collect { if (it == CameraMoveReason.Gesture) centerOnNextFix = false }
    }
    // While the map follows the user, each new fix moves it along (a newer fix cuts the move short).
    LaunchedEffect(locationState, moves) {
        snapshotFlow { locationState.lastLocation?.position?.takeIf { moves.following } }
            .filterNotNull()
            .collectLatest { moves.follow(it) }
    }

    return {
        val step =
            myLocationStep(
                permission = locationState.permission,
                trackingUnavailable = locationState.status is LocationTrackingStatus.Unavailable,
                hasFix = locationState.lastLocation != null,
            )
        when (step) {
            MyLocationStep.RetryThenCenter -> {
                centerOnNextFix = true
                scope.launch {
                    val recovered =
                        retryRecovers(
                            retry = locationState::retry,
                            unavailable = snapshotFlow { locationState.status is LocationTrackingStatus.Unavailable },
                        )
                    // The status collector above may already have explained it and ended the request.
                    if (!recovered && centerOnNextFix) {
                        centerOnNextFix = false
                        explainLocationOff()
                    }
                }
            }

            MyLocationStep.MoveToLastFix -> {
                locationState.lastLocation?.let { moveTo(it) }
            }

            MyLocationStep.CenterOnNextFix -> {
                centerOnNextFix = true
            }

            MyLocationStep.ExplainPermissionOff -> {
                explainPermissionOff()
            }

            MyLocationStep.RequestPermission -> {
                centerOnNextFix = true
                locationState.requestPermission()
            }
        }
    }
}

/**
 * Moves the camera to [point] at [zoom]. With [rooms], the map its page leaves in view (see
 * [openedRoom]), the place lands in its middle ([centreShowing]): the move waits for the page to
 * open, at most [OPEN_ROOM_WAIT_MS], so it is one move and not a second one after it. A finger that
 * moved the map meanwhile has put it where the user wants it: then the map stays.
 */
private suspend fun MapState.moveToPlace(
    moves: CameraMoves,
    point: GeoPoint,
    zoom: Double,
    rooms: Flow<DpRect?>?,
) {
    val before = cameraPosition
    val room = rooms?.let { openedRoom(it) }
    if (cameraPosition != before && cameraMoveReason == CameraMoveReason.Gesture) return
    val centre = centreShowing(point, room, viewport?.size, zoom, cameraPosition.bearing)
    moves.toPlace(Position(longitude = centre.lon, latitude = centre.lat), zoom)
}

/**
 * Moves the camera to a tapped route step at [point], in the middle of the map its page leaves in
 * view ([routeRoom] of [rooms]: the sheet lowered from its top has come to rest). A finger that moved
 * the map meanwhile has put it where the user wants it: then the map stays.
 */
private suspend fun MapState.moveToStep(
    moves: CameraMoves,
    point: GeoPoint,
    rooms: Flow<PageRoom?>,
) {
    val before = cameraPosition
    val room = routeRoom(rooms)
    if (cameraPosition != before && cameraMoveReason == CameraMoveReason.Gesture) return
    val centre = centreShowing(point, room, viewport?.size, STEP_ZOOM, cameraPosition.bearing)
    moves.toPlace(Position(longitude = centre.lon, latitude = centre.lat), STEP_ZOOM)
}

/** The camera of [this] map for [keepTappedInView] and [keepTrackMarkInView], moved by [moves]. */
private fun MapState.keepInViewMap(moves: CameraMoves): KeepInViewMap =
    object : KeepInViewMap {
        override val size: DpSize? get() = viewport?.size
        override val moving: Flow<Boolean> = snapshotFlow { isCameraMoving }
        override val camera: MapView get() = MapView.of(cameraPosition)

        override fun screenPoint(point: GeoPoint): DpOffset? =
            screenLocationFromPosition(Position(longitude = point.lon, latitude = point.lat))

        override suspend fun centreOn(centre: DpOffset) {
            val target = positionFromScreenLocation(centre) ?: return
            moves.step(CameraUpdate(center = target))
        }
    }

/** Where the camera rests for [customAreaInView] and [regionNotice]. */
internal data class MapRestView(
    val lon: Double,
    val lat: Double,
    val zoom: Double,
    val view: AreaBounds? = null,
)

/**
 * Whether a whole custom area in [areas] should draw the map at [rest]: when one holds the resting
 * centre, or—when no region or world map is on the phone ([hasRegions] false) and zoomed in at
 * least to [RegionNotice.MIN_ZOOM]—when the visible map touches one, so a map without regions does
 * not go blank while a kept area is still on screen. With regions on the phone, the centre rule
 * stays so a small area does not shadow a whole region around it.
 */
internal fun customAreaInView(
    rest: MapRestView?,
    areas: List<AreaBounds>,
    hasRegions: Boolean,
): Boolean {
    if (rest == null || areas.isEmpty()) return false
    if (areas.any { it.holds(rest.lon, rest.lat) }) return true
    return !hasRegions && rest.zoom >= RegionNotice.MIN_ZOOM && rest.view != null && areas.any { it.overlaps(rest.view) }
}

/**
 * The styles the map tries, in order: where a whole custom area is in view ([areaInView]) and Offline
 * mode is on or regions are on the phone ([hasRegions]), the online list and then the regions' style,
 * with or without a connection; else the online list ([online]) as it is; in Offline mode only the
 * downloaded regions' style ([regions]); with regions on the phone, that style also as the list's last
 * entry, and first while the phone has no connection (an online style's cached copy would otherwise
 * draw, with no tiles, instead of falling back). Online with Offline mode off and no regions, the
 * list is [online], over an area too.
 */
fun mapStyleList(
    online: List<ServerEntry>,
    regions: ServerEntry,
    offlineMode: Boolean,
    hasRegions: Boolean,
    connected: Boolean,
    areaInView: Boolean = false,
): List<ServerEntry> =
    when {
        // A custom area draws from the online style's kept copy, also in Offline mode (its style is
        // answered from that copy, every other online style fails at once), the regions after it.
        // Online with Offline mode off and no regions nothing changes, also over an area.
        areaInView && (offlineMode || hasRegions) -> online + regions

        offlineMode -> listOf(regions)

        !hasRegions -> online

        !connected -> listOf(regions) + online

        else -> online + regions
    }

/**
 * Offline mode and the downloaded regions on the map: the notice of the region around the map's
 * resting centre (from zoom 7, in Offline mode or without a connection), what a tap on it does
 * (Download, with the mobile-data question; else Offline maps), its dismissal for this run, and
 * "is ready" for 2 s after its download ends.
 */
@Composable
private fun mapRegionsUi(
    regions: Regions,
    mapState: MapState,
    rest: MapRestView?,
    onRest: (MapRestView) -> Unit,
    areas: List<AreaBounds>,
    offlineMode: Boolean,
    connected: Boolean,
    wifiOnly: Boolean,
    onOfflineModeChange: (Boolean) -> Unit,
    onOpenOfflineMaps: () -> Unit,
): MapRegionsUi {
    val phone by regions.downloads.state.collectAsStateWithLifecycle()
    val catalog by regions.catalog.state.collectAsStateWithLifecycle()
    val boundaries by regions.boundaries.collectAsStateWithLifecycle()
    val dismissed by regions.dismissedNotices.collectAsStateWithLifecycle()
    // Metered or not, for the mobile-data question; from the same default network as [connected].
    val network by regions.network.collectAsStateWithLifecycle()
    // Where the camera rests: the notice (and whether a custom area is in view) does not change while the map moves.
    val reportRest by rememberUpdatedState(onRest)
    LaunchedEffect(mapState) {
        snapshotFlow { if (mapState.isCameraMoving) null else mapState.viewport }
            .filterNotNull()
            .collectLatest { viewport ->
                delay(CAMERA_REST_MS)
                val camera = viewport.cameraPosition
                val bounds = viewport.visibleBounds
                val lon = ((camera.center.longitude + 180.0) % 360.0 + 360.0) % 360.0 - 180.0
                val view =
                    viewBox(bounds.west, bounds.south, bounds.east, bounds.north)
                        ?.let { AreaBounds(it.west, it.south, it.east, it.north) }
                reportRest(MapRestView(lon, camera.center.latitude, camera.zoom, view))
            }
    }
    // The region whose download the notice followed; once it is on the phone, "is ready" for 2 s.
    var following by remember { mutableStateOf<String?>(null) }
    var ready by remember { mutableStateOf<String?>(null) }
    LaunchedEffect(phone.installed, following) {
        val id = following ?: return@LaunchedEffect
        if (phone.installed(id) != null) {
            following = null
            ready = id
        }
    }
    // Its own effect: the one above restarts as it clears what it follows.
    LaunchedEffect(ready) {
        if (ready != null) {
            delay(RegionNotice.READY_FOR_MS)
            ready = null
        }
    }
    val at = rest
    val notice =
        at?.let { (lon, lat, zoom) ->
            regionNotice(offlineMode || !connected, zoom, lon, lat, catalog.tree, boundaries, phone, dismissed, ready, areas)
        }
    val noticeRegion = (notice as? RegionNotice.Downloading)?.id ?: (notice as? RegionNotice.Waiting)?.id
    LaunchedEffect(noticeRegion) { if (noticeRegion != null) following = noticeRegion }
    val actions =
        remember(regions) {
            RegionActions(onDownload = { id, any -> regions.download(id, any) })
        }
    val questions = rememberRegionQuestions(RegionsUi(catalog, phone, network, wifiOnly), actions)
    RegionQuestionDialogs(questions, actions)
    return MapRegionsUi(
        offlineMode = offlineMode,
        notice = notice,
        onNoticeTap = {
            if (notice is RegionNotice.Download) {
                questions.download(RegionRow(notice.id, notice.name, RegionRowState.NotOnPhone(notice.bytes)))
                following = notice.id
            } else {
                onOpenOfflineMaps()
            }
        },
        onDismissNotice = { (notice as? RegionNotice.Download)?.let { regions.dismissNotice(it.id) } },
        onOfflineModeChange = onOfflineModeChange,
        onOpenOfflineMaps = onOpenOfflineMaps,
    )
}

@Composable
private fun OverpassLayerIdle(
    mapState: MapState,
    servers: List<String>,
    online: Boolean,
    layerHeld: State<Boolean>,
    key: Any,
    onIdle: (view: GeoBox, zoom: Double, servers: List<String>, online: Boolean) -> Unit,
) {
    LaunchedEffect(mapState, key, servers, online) {
        snapshotFlow { if (mapState.isCameraMoving) null else mapState.viewport }
            .filterNotNull()
            .collectLatest { viewport ->
                delay(CAMERA_REST_MS)
                // Typed coordinates and a dropped pin never leave the phone (layerMayAsk), not even as a cell.
                if (layerHeld.value) return@collectLatest
                val bounds = viewport.visibleBounds
                // A view across the antimeridian is left out (no box can say it to Overpass).
                val view = viewBox(bounds.west, bounds.south, bounds.east, bounds.north) ?: return@collectLatest
                onIdle(view, viewport.cameraPosition.zoom, servers, online)
            }
    }
}

@Composable
private fun ForagingFindIdle(
    mapState: MapState,
    serversKey: List<ServerEntry>,
    online: Boolean,
    layerHeld: State<Boolean>,
    layer: to.pubky.maps.place.ForagingFindLayer,
    typed: to.pubky.maps.typed.TypedServices?,
    writes: WriteController?,
) {
    val index =
        typed
            ?.index
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val own = writes?.own?.collectAsStateWithLifecycle()?.value
    val typedFinds =
        remember(typed != null, index?.posts, own?.typedPosts, own?.deletedTypedPosts, own?.viewer) {
            if (typed == null || index == null) {
                emptyList()
            } else {
                val sent =
                    own
                        ?.viewer
                        ?.let { viewer ->
                            to.pubky.maps.typed
                                .sentViews(own.typedPosts, viewer)
                        }.orEmpty()
                to.pubky.maps.typed.mergeTypedPosts(
                    index.posts,
                    sent,
                    emptyList(),
                    own?.deletedTypedPosts.orEmpty(),
                )
            }
        }
    val typedPoints = own?.points.orEmpty()
    val latestFinds by rememberUpdatedState(typedFinds)
    val latestPoints by rememberUpdatedState(typedPoints)
    val latestNormalize by rememberUpdatedState<(String) -> String> { link -> writes?.normalize(link) ?: link }
    val serverUrls = remember(serversKey) { serversKey.map { it.url } }
    LaunchedEffect(layer, typedFinds, typedPoints) {
        layer.updateTypedFinds(typedFinds, typedPoints, latestNormalize)
    }
    LaunchedEffect(mapState, layer, serverUrls, online) {
        snapshotFlow { if (mapState.isCameraMoving) null else mapState.viewport }
            .filterNotNull()
            .collectLatest { viewport ->
                delay(CAMERA_REST_MS)
                if (layerHeld.value) return@collectLatest
                val bounds = viewport.visibleBounds
                val view = viewBox(bounds.west, bounds.south, bounds.east, bounds.north) ?: return@collectLatest
                layer.onCameraIdle(
                    view = view,
                    zoom = viewport.cameraPosition.zoom,
                    online = online,
                    servers = serverUrls,
                    typedFinds = latestFinds,
                    typedPoints = latestPoints,
                    normalize = latestNormalize,
                )
            }
    }
}

@Immutable
private class SatelliteImageryState(
    val credits: List<AttributionLink>,
    val noSharperImagery: Boolean,
)

@Composable
private fun UserLocationIndicator(locationState: LocationState) {
    LocationIndicatorLayer(
        id = USER_LOCATION_LAYER_ID,
        locationState = locationState,
        bearingAccuracyColor = const(MapColors.LocationBearingAccuracy),
        accuracyRadiusColor = MapColors.LocationAccuracyFill,
        accuracyRadiusBorderColor = MapColors.LocationAccuracyBorder,
        topImage = LocationIndicatorDefaults.topImage(color = MapColors.LocationDot),
        bearingImage = LocationIndicatorDefaults.bearingImage(color = MapColors.LocationDot),
    )
}

@Composable
private fun rememberSatelliteImageryState(
    mapState: MapState,
    servers: ServerLists,
    typeTiles: Pair<MapType, ServerEntry>?,
    windowState: MutableState<SatelliteLayerWindow?>,
): SatelliteImageryState {
    val satelliteServers = servers[Service.Satellite]
    val satelliteWinner = typeTiles?.takeIf { it.first == MapType.Satellite }?.second
    LaunchedEffect(mapState, satelliteServers, satelliteWinner) {
        if (satelliteWinner == null) {
            windowState.value = null
            return@LaunchedEffect
        }
        snapshotFlow {
            Triple(mapState.isCameraMoving, mapState.viewport, mapState.cameraPosition)
        }.collect { (moving, viewport, cam) ->
            val bounds =
                viewport?.visibleBounds?.let { b ->
                    SatelliteViewBounds(b.west, b.south, b.east, b.north)
                }
            val updated =
                nextSatelliteLayerWindow(
                    current = windowState.value,
                    moving = moving,
                    zoom = cam.zoom,
                    bounds = bounds,
                    center = mapPoint(cam.center.latitude, cam.center.longitude),
                )
            if (updated != windowState.value) windowState.value = updated
        }
    }
    val density = LocalDensity.current.density
    val credits by remember(satelliteServers, satelliteWinner, density) {
        derivedStateOf {
            if (satelliteWinner == null) return@derivedStateOf emptyList()
            val cam = mapState.cameraPosition
            satelliteCreditsOf(
                servers = satelliteServers,
                winner = satelliteWinner,
                center = mapPoint(cam.center.latitude, cam.center.longitude),
                zoom = cam.zoom,
                density = density,
            )
        }
    }
    val noSharperImagery by remember(satelliteServers, satelliteWinner, density) {
        derivedStateOf {
            if (satelliteWinner == null) return@derivedStateOf false
            val cam = mapState.cameraPosition
            showNoSharperImageryNote(
                satelliteActive = true,
                servers = satelliteServers,
                winner = satelliteWinner,
                center = mapPoint(cam.center.latitude, cam.center.longitude),
                zoom = cam.zoom,
                density = density,
            )
        }
    }
    return SatelliteImageryState(credits, noSharperImagery)
}

@Stable
private class ForagingMapState(
    val on: Boolean,
    val cellsState: State<List<ForagingForecast>?>,
    val forestsState: State<List<ForagingForest>?>,
    val findsState: State<List<ForagingFindArea>?>,
    val pickedCellState: MutableState<ForagingFindCell?>,
    val selectedForaging: ForagingForecast?,
    val selectedForest: ForagingForest?,
    val selectedFind: ForagingFindArea?,
    val activeCell: ForagingCell?,
    val pickingFind: Boolean,
    val areaPicking: MutableState<Boolean>,
    val forestSummary: ForestSummary?,
    val cellFinds: List<ForagingFindArea>,
    val findsUnreachable: Boolean,
    val regions: Map<ForagingCell, CellRegionLookup>,
    val credits: List<AttributionLink>,
    val unreachable: Boolean,
    val anyLayerUnreachable: Boolean,
    val openCell: (ForagingForecast) -> Unit,
    val openForest: (ForagingForest) -> Unit,
    val openFind: (ForagingFindArea) -> Unit,
    val closeSheets: () -> Unit,
    val clearSelection: () -> Unit,
    val retryAll: () -> Unit,
    val retryFinds: () -> Unit,
    val startSharePicker: (
        userPosition: Position?,
        cameraCenter: Position,
        currentZoom: Double,
        onMove: (Position, Double) -> Unit,
    ) -> Unit,
    val cancelPicker: () -> Unit,
    val finishPicker: () -> Unit,
)

@Composable
private fun rememberForagingMapState(
    places: PlaceServices?,
    servers: ServerLists,
    shownDetails: List<MapDetail>,
    guiding: () -> Boolean,
    onPrepareOpen: () -> Unit,
): ForagingMapState {
    val foragingLayer = places?.foraging
    val foragingState =
        foragingLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val foragingForestLayer = places?.foragingForests
    val foragingForestState =
        foragingForestLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val foragingFindLayer = places?.foragingFinds
    val foragingFindState =
        foragingFindLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val foragingOn = MapDetail.Foraging in shownDetails
    val foragingRegions =
        foragingLayer
            ?.regions
            ?.collectAsStateWithLifecycle()
            ?.value
            .orEmpty()
    LaunchedEffect(foragingLayer, foragingForestLayer, foragingFindLayer, foragingOn) {
        if (!foragingOn) {
            foragingLayer?.hide()
            foragingForestLayer?.hide()
            foragingFindLayer?.hide()
        }
    }
    val foragingCells =
        rememberUpdatedState(
            foragingState?.takeIf { foragingOn && !it.zoomedOut }?.cells?.takeIf { it.isNotEmpty() },
        )
    val foragingForests =
        rememberUpdatedState(
            foragingForestState?.takeIf { foragingOn && !it.zoomedOut }?.places?.takeIf { it.isNotEmpty() },
        )
    val foragingFinds =
        rememberUpdatedState(
            foragingFindState?.takeIf { foragingOn && !it.zoomedOut }?.cells?.takeIf { it.isNotEmpty() },
        )
    var selectedForaging by rememberSaveable(stateSaver = ForagingForecastSaver) {
        mutableStateOf<ForagingForecast?>(null)
    }
    var selectedForagingForest by rememberSaveable(stateSaver = ForagingForestSaver) {
        mutableStateOf<ForagingForest?>(null)
    }
    var selectedForagingFind by rememberSaveable(stateSaver = ForagingFindAreaSaver) {
        mutableStateOf<ForagingFindArea?>(null)
    }
    val foragingAreaPicking = remember { mutableStateOf(false) }
    var pickingForagingFind by rememberSaveable { mutableStateOf(false) }
    val pickedForagingCellState = remember { mutableStateOf<ForagingFindCell?>(null) }
    LaunchedEffect(foragingOn) {
        if (!foragingOn) {
            selectedForaging = null
            selectedForagingForest = null
            selectedForagingFind = null
            pickingForagingFind = false
        }
    }
    val activeForagingCell =
        selectedForaging?.cell
            ?: selectedForagingForest?.let { foragingCellOf(it.lat, it.lon) }
            ?: selectedForagingFind?.cell?.parentCell

    fun openForaging(forecast: ForagingForecast) {
        if (guiding() || foragingAreaPicking.value) return
        onPrepareOpen()
        selectedForagingForest = null
        selectedForagingFind = null
        selectedForaging = forecast
    }

    fun openForagingForest(forest: ForagingForest) {
        if (guiding() || foragingAreaPicking.value) return
        onPrepareOpen()
        selectedForagingFind = null
        val cell = foragingCellOf(forest.lat, forest.lon)
        selectedForaging = foragingState?.cells?.firstOrNull { it.cell == cell } ?: foragingLayer?.forecastOf(cell)
        selectedForagingForest = forest
    }

    fun openForagingFind(find: ForagingFindArea) {
        if (guiding() || foragingAreaPicking.value) return
        onPrepareOpen()
        selectedForagingForest = null
        selectedForaging =
            foragingState?.cells?.firstOrNull { it.cell == find.cell.parentCell }
                ?: foragingLayer?.forecastOf(find.cell.parentCell)
        selectedForagingFind = find
    }

    val forestSummary =
        if (selectedForagingForest == null && selectedForagingFind == null && selectedForaging != null) {
            foragingForestLayer
                ?.forestsInCell(selectedForaging!!.cell)
                ?.let { summarizeForests(it) }
                ?.takeIf { it.total > 0 }
        } else {
            null
        }
    val cellFinds =
        if (selectedForagingFind == null && selectedForagingForest == null && selectedForaging != null) {
            foragingFindLayer?.findsInCell(selectedForaging!!.cell).orEmpty()
        } else {
            emptyList()
        }
    val credits =
        if (foragingCells.value != null) {
            servers[Service.OpenMeteo].flatMap { it.attribution }
        } else {
            emptyList()
        }
    return ForagingMapState(
        on = foragingOn,
        cellsState = foragingCells,
        forestsState = foragingForests,
        findsState = foragingFinds,
        pickedCellState = pickedForagingCellState,
        selectedForaging = selectedForaging,
        selectedForest = selectedForagingForest,
        selectedFind = selectedForagingFind,
        activeCell = activeForagingCell,
        pickingFind = pickingForagingFind,
        areaPicking = foragingAreaPicking,
        forestSummary = forestSummary,
        cellFinds = cellFinds,
        findsUnreachable = foragingOn && foragingFindState?.unreachable == true,
        regions = foragingRegions,
        credits = credits,
        unreachable = foragingState?.unreachable == true,
        anyLayerUnreachable = foragingState?.unreachable == true || foragingForestState?.unreachable == true,
        openCell = ::openForaging,
        openForest = ::openForagingForest,
        openFind = ::openForagingFind,
        closeSheets = {
            selectedForaging = null
            selectedForagingForest = null
            selectedForagingFind = null
        },
        clearSelection = {
            selectedForaging = null
            selectedForagingForest = null
            selectedForagingFind = null
            pickingForagingFind = false
        },
        retryAll = {
            foragingLayer?.tryAgain()
            foragingForestLayer?.tryAgain()
            foragingFindLayer?.tryAgain()
        },
        retryFinds = { foragingFindLayer?.tryAgain() },
        startSharePicker = { userPosition, cameraCenter, currentZoom, onMove ->
            val cell = activeForagingCell
            selectedForaging = null
            selectedForagingForest = null
            selectedForagingFind = null
            pickingForagingFind = true
            foragingPickerTarget(
                userPosition = userPosition,
                cell = cell,
                cameraCenter = cameraCenter,
                currentZoom = currentZoom,
            )?.let { (target, zoom) -> onMove(target, zoom) }
        },
        cancelPicker = { pickingForagingFind = false },
        finishPicker = { pickingForagingFind = false },
    )
}

@Composable
private fun foragingIdleEffects(
    mapState: MapState,
    places: PlaceServices?,
    servers: ServerLists,
    foraging: ForagingMapState,
    online: Boolean,
    layerHeld: State<Boolean>,
    areaPickerOpen: Boolean,
    typedPosts: Boolean,
    writes: WriteController?,
): ForagingFindCell? {
    val foragingLayer = places?.foraging
    val foragingForestLayer = places?.foragingForests
    val foragingFindLayer = places?.foragingFinds
    val openMeteoServers = remember(servers) { servers[Service.OpenMeteo].map { it.url } }
    val overpassServers = remember(servers) { servers[Service.Overpass].map { it.url } }
    val photonServers = remember(servers) { servers[Service.Photon].map { it.url } }
    LaunchedEffect(foragingLayer, foraging.activeCell, photonServers, online) {
        val cell = foraging.activeCell ?: return@LaunchedEffect
        if (online) foragingLayer?.lookupRegion(cell, photonServers)
    }
    if (foragingLayer != null && foraging.on) {
        OverpassLayerIdle(mapState, openMeteoServers, online, layerHeld, foragingLayer, foragingLayer::onCameraIdle)
    }
    if (foragingForestLayer != null && foraging.on) {
        OverpassLayerIdle(mapState, overpassServers, online, layerHeld, foragingForestLayer, foragingForestLayer::onCameraIdle)
    }
    if (foragingFindLayer != null && foraging.on) {
        ForagingFindIdle(
            mapState = mapState,
            serversKey = servers[Service.Pinakes],
            online = online,
            layerHeld = layerHeld,
            layer = foragingFindLayer,
            typed = places.typed.takeIf { typedPosts },
            writes = writes,
        )
    }
    val pickedForagingCell =
        if (foraging.pickingFind) {
            val center = mapState.cameraPosition.center
            foragingFindCellOf(center.latitude, center.longitude)
        } else {
            null
        }
    SideEffect {
        foraging.pickedCellState.value = pickedForagingCell
        foraging.areaPicking.value = areaPickerOpen || foraging.pickingFind
    }
    LaunchedEffect(foragingLayer, pickedForagingCell?.parentCell, photonServers, online) {
        val cell = pickedForagingCell?.parentCell ?: return@LaunchedEffect
        if (online) foragingLayer?.lookupRegion(cell, photonServers)
    }
    return pickedForagingCell
}

@Stable
private class MapDetailLayers(
    val typeTiles: State<Pair<MapType, ServerEntry>?>,
    val overlayTiles: State<List<Pair<MapDetail, ServerEntry>>>,
    val photoTiles: State<StreetPhotoTiles?>,
    val btcMapPlaces: State<List<BitcoinPlace>?>,
    val bitcoinOsmPlaces: State<List<BitcoinPlace>?>,
    val wheelchairPlaces: State<List<WheelchairPlace>?>,
    val veganPlaces: State<List<VeganPlace>?>,
    val trailWays: State<List<TrailWay>?>,
    val overpassServers: List<String>,
    val btcMapAttribution: List<AttributionLink>,
    val layersUi: MapLayersUi?,
) {
    val satelliteActive: Boolean get() = typeTiles.value?.first == MapType.Satellite
    val creditOsm: Boolean get() = bitcoinOsmPlaces.value != null || veganPlaces.value != null || trailWays.value != null

    fun creditLayers(satelliteCredits: List<AttributionLink>): List<AttributionLink> =
        (
            if (satelliteActive) {
                satelliteCredits
            } else {
                typeTiles.value
                    ?.second
                    ?.attribution
                    .orEmpty()
            }
        ) +
            overlayTiles.value.flatMap { it.second.attribution } +
            listOfNotNull(photoTiles.value?.let { streetPhotoCredit(it) }) +
            (if (btcMapPlaces.value != null) btcMapAttribution else emptyList())
}

@Composable
private fun rememberMapDetailLayers(
    places: PlaceServices?,
    servers: ServerLists,
    layerChoice: MapLayerChoice,
    currentStyleUrl: String?,
    foraging: ForagingMapState,
    offlineMode: Boolean,
    hasRegionsSetting: Boolean,
    layers: MapLayerConfig,
    onOfflineModeChange: (Boolean) -> Unit,
): MapDetailLayers {
    val shownDetails = layerChoice.shownDetails
    val streetPhotosLayer = MapDetail.StreetPhotos in shownDetails
    val photoLayer = places?.streetPhotoLayer
    val photoLayerState =
        photoLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val panoramaxServers = remember(servers) { servers[Service.Panoramax].map { it.url } }
    LaunchedEffect(photoLayer, streetPhotosLayer, panoramaxServers) {
        if (streetPhotosLayer) photoLayer?.show(panoramaxServers) else photoLayer?.hide()
    }
    val photoTiles = rememberUpdatedState((photoLayerState as? StreetPhotoLayerState.Shown)?.tiles)
    // Street view's minimap draws the style the map draws.
    val walk = places?.streetWalk
    SideEffect { walk?.mapStyle = currentStyleUrl }

    val bitcoinLayer = places?.bitcoin
    val bitcoinState =
        bitcoinLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val bitcoinOn = MapDetail.Bitcoin in shownDetails
    val btcMapServers = remember(servers) { servers[Service.BtcMap].map { it.url } }
    LaunchedEffect(bitcoinLayer, bitcoinOn, btcMapServers, layerChoice.usable) {
        if (bitcoinOn) bitcoinLayer?.show(btcMapServers, online = layerChoice.usable) else bitcoinLayer?.hide()
    }
    val btcMapPlaces =
        rememberUpdatedState(
            (bitcoinState as? BitcoinLayerState.Shown)?.places?.takeIf { bitcoinOn && it.isNotEmpty() },
        )
    val bitcoinOsmPlaces =
        rememberUpdatedState(
            (bitcoinState as? BitcoinLayerState.Shown)?.osmPlaces?.takeIf { bitcoinOn && it.isNotEmpty() },
        )
    val bitcoinDrawn = btcMapPlaces.value != null || bitcoinOsmPlaces.value != null
    val bitcoinUnreachable =
        bitcoinState == BitcoinLayerState.Unreachable || (bitcoinState as? BitcoinLayerState.Shown)?.unreachable == true

    val wheelchairLayer = places?.wheelchair
    val wheelchairState =
        wheelchairLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val wheelchairOn = MapDetail.Wheelchair in shownDetails
    val overpassServers = remember(servers) { servers[Service.Overpass].map { it.url } }
    LaunchedEffect(wheelchairLayer, wheelchairOn) { if (!wheelchairOn) wheelchairLayer?.hide() }
    val wheelchairPlaces =
        rememberUpdatedState(
            wheelchairState?.takeIf { wheelchairOn && !it.zoomedOut }?.places?.takeIf { it.isNotEmpty() },
        )

    val veganLayer = places?.vegan
    val veganState =
        veganLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val veganOn = MapDetail.Vegan in shownDetails
    LaunchedEffect(veganLayer, veganOn) { if (!veganOn) veganLayer?.hide() }
    val veganPlaces =
        rememberUpdatedState(
            veganState?.takeIf { veganOn && !it.zoomedOut }?.places?.takeIf { it.isNotEmpty() },
        )

    val trailConditionsLayer = places?.trailConditions
    val trailConditionsState =
        trailConditionsLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val trailConditionsOn = MapDetail.TrailConditions in shownDetails
    LaunchedEffect(trailConditionsLayer, trailConditionsOn) { if (!trailConditionsOn) trailConditionsLayer?.hide() }
    val trailWays =
        rememberUpdatedState(
            trailConditionsState?.takeIf { trailConditionsOn && !it.zoomedOut }?.places?.takeIf { it.isNotEmpty() },
        )

    val tileLayers = places?.tileLayers
    val tileStates =
        tileLayers
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
            .orEmpty()
    val tileServices = remember(layerChoice) { layerChoice.tileServices() }
    LaunchedEffect(tileLayers, tileServices, servers) {
        if (tileLayers == null) return@LaunchedEffect
        for (service in TILE_LAYER_SERVICES) {
            if (service in tileServices) tileLayers.show(service, servers[service]) else tileLayers.hide(service)
        }
    }

    fun shownServer(service: Service?): ServerEntry? = service?.let { (tileStates[it] as? TileLayerState.Shown)?.server }
    val typeTiles = rememberUpdatedState(shownServer(layerChoice.shownType.service)?.let { layerChoice.shownType to it })
    val overlayTiles =
        rememberUpdatedState(
            shownDetails.filter { it.service in TILE_LAYER_SERVICES }.mapNotNull { detail ->
                shownServer(detail.service)?.let { detail to it }
            },
        )
    // Only where both runners are, so every toggle of the panel draws what it says.
    val layersUi =
        if (photoLayer != null && tileLayers != null) {
            MapLayersUi(
                // The button counts a layer only once its tiles or data are on the map.
                choice =
                    layerChoice.withNotDrawn(
                        tileStates = tileStates,
                        streetPhotosDrawn = photoTiles.value != null,
                        bitcoinDrawn = bitcoinDrawn,
                        wheelchairUnreachable = wheelchairOn && wheelchairState?.unreachable == true,
                        veganUnreachable = veganOn && veganState?.unreachable == true,
                        trailConditionsUnreachable = trailConditionsOn && trailConditionsState?.unreachable == true,
                        foragingUnreachable =
                            foraging.on && foraging.cellsState.value == null && foraging.unreachable,
                    ),
                onMapTypeChange = layers.onMapTypeChange,
                onDetailChange = layers.onMapDetailChange,
                unreachable =
                    unreachableLayers(
                        layerChoice,
                        streetPhotosUnreachable = photoLayerState == StreetPhotoLayerState.Unreachable,
                        tileStates = tileStates,
                        bitcoinUnreachable = bitcoinUnreachable,
                        wheelchairUnreachable = wheelchairOn && wheelchairState?.unreachable == true,
                        veganUnreachable = veganOn && veganState?.unreachable == true,
                        trailConditionsUnreachable = trailConditionsOn && trailConditionsState?.unreachable == true,
                        foragingUnreachable = foraging.on && foraging.anyLayerUnreachable,
                    ),
                onRetry = {
                    if (photoLayerState == StreetPhotoLayerState.Unreachable) photoLayer.show(panoramaxServers)
                    if (bitcoinUnreachable) bitcoinLayer.show(btcMapServers, online = layerChoice.usable)
                    wheelchairLayer?.tryAgain()
                    veganLayer?.tryAgain()
                    trailConditionsLayer?.tryAgain()
                    foraging.retryAll()
                    for (service in tileServices) tileLayers.retry(service, servers[service])
                },
                bitcoinNeedsList = bitcoinNeedsList(layerChoice, needsConnection = bitcoinState == BitcoinLayerState.NeedsConnection),
                offlineMode = offlineMode.takeIf { hasRegionsSetting },
                onOfflineModeChange = onOfflineModeChange,
            )
        } else {
            null
        }
    val btcMapAttribution = remember(servers) { servers[Service.BtcMap].flatMap { it.attribution } }
    return MapDetailLayers(
        typeTiles = typeTiles,
        overlayTiles = overlayTiles,
        photoTiles = photoTiles,
        btcMapPlaces = btcMapPlaces,
        bitcoinOsmPlaces = bitcoinOsmPlaces,
        wheelchairPlaces = wheelchairPlaces,
        veganPlaces = veganPlaces,
        trailWays = trailWays,
        overpassServers = overpassServers,
        btcMapAttribution = btcMapAttribution,
        layersUi = layersUi,
    )
}

@Composable
private fun DetailLayersIdleEffects(
    mapState: MapState,
    places: PlaceServices?,
    shownDetails: List<MapDetail>,
    overpassServers: List<String>,
    online: Boolean,
    layerHeld: State<Boolean>,
) {
    // Kept regions and custom areas add OpenStreetMap bitcoin places that BTC Map lacks when resting from zoom 14.
    val bitcoinLayer = places?.bitcoin
    if (bitcoinLayer != null && MapDetail.Bitcoin in shownDetails) {
        LaunchedEffect(mapState, bitcoinLayer) {
            snapshotFlow { if (mapState.isCameraMoving) null else mapState.viewport }
                .filterNotNull()
                .collectLatest { viewport ->
                    delay(CAMERA_REST_MS)
                    val bounds = viewport.visibleBounds
                    val view = viewBox(bounds.west, bounds.south, bounds.east, bounds.north) ?: return@collectLatest
                    bitcoinLayer.onCameraIdle(view, viewport.cameraPosition.zoom)
                }
        }
    }
    // The wheelchair access and vegan layers ask Overpass for the view when the camera rests, or draw
    // kept regions and areas offline.
    val wheelchairLayer = places?.wheelchair
    if (wheelchairLayer != null && MapDetail.Wheelchair in shownDetails) {
        OverpassLayerIdle(mapState, overpassServers, online, layerHeld, wheelchairLayer, wheelchairLayer::onCameraIdle)
    }
    val veganLayer = places?.vegan
    if (veganLayer != null && MapDetail.Vegan in shownDetails) {
        OverpassLayerIdle(mapState, overpassServers, online, layerHeld, veganLayer, veganLayer::onCameraIdle)
    }
    val trailConditionsLayer = places?.trailConditions
    if (trailConditionsLayer != null && MapDetail.TrailConditions in shownDetails) {
        OverpassLayerIdle(
            mapState,
            overpassServers,
            online,
            layerHeld,
            trailConditionsLayer,
            trailConditionsLayer::onCameraIdle,
        )
    }
}

@Stable
private class MapDirectionsState(
    val startDirections: StartDirections?,
    val directionsUi: DirectionsUi?,
)

@Composable
private fun rememberMapDirections(
    directions: DirectionsController?,
    directionsState: Directions?,
    foundRoute: RouteStatus.Found?,
    foundTransit: RouteStatus.TransitFound?,
    pageRoomsOf: (String) -> Flow<PageRoom?>,
    mapState: MapState,
    moves: CameraMoves,
    locationState: LocationState,
    startController: SearchController?,
    onChooseEnd: (RouteEndChoice) -> Unit,
    onOpenMapData: () -> Unit,
    onOpenPlace: (PlaceRef) -> Unit,
    onShareFile: ((SharedFile) -> Unit)?,
    openIn: OpenInApps?,
    routeHostPlace: PlaceRef?,
    offlineMode: Boolean,
    onTurnOffOfflineMode: () -> Unit,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
): MapDirectionsState {
    // A found route is fitted into the map its place page leaves in view, once per route
    // (Directions.routeToFit): coming back from Settings or a recreated activity (dark mode, language)
    // keeps the user's pan. One found while the page covers the map (another mode picked with the
    // steps open, the sheet at its top) waits until the sheet rests with the map in view, at a lower
    // stop however little map it leaves (routeRoom, PageRoom.holdsRoute).
    LaunchedEffect(foundRoute) {
        val dir = directions ?: return@LaunchedEffect
        val open = directionsState ?: return@LaunchedEffect
        val route = open.routeToFit?.route ?: return@LaunchedEffect
        val room = routeRoom(pageRoomsOf(open.placeUri))
        // A step tapped during the wait is what the map shows (DirectionsController.showStep).
        if (dir.directions.value
                ?.routeToFit
                ?.route != route
        ) {
            return@LaunchedEffect
        }
        dir.routeFitted(route)
        moves.toFit(
            BoundingBox(
                west = route.points.minOf { it.lon },
                south = route.points.minOf { it.lat },
                east = route.points.maxOf { it.lon },
                north = route.points.maxOf { it.lat },
            ),
            CameraFit(fitPadding = routeFitPadding(room, mapState.viewport?.size)),
        )
    }
    LaunchedEffect(directionsState?.shownTransitLine?.id, directionsState?.request) {
        val dir = directions ?: return@LaunchedEffect
        val open = directionsState ?: return@LaunchedEffect
        val trip = open.transitTripToFit ?: return@LaunchedEffect
        val bounds = trip.boundingBox() ?: return@LaunchedEffect
        val room = routeRoom(pageRoomsOf(open.placeUri))
        if (dir.directions.value
                ?.transitTripToFit
                ?.id != trip.id
        ) {
            return@LaunchedEffect
        }
        dir.transitTripFitted(trip)
        moves.toFit(bounds, CameraFit(fitPadding = routeFitPadding(room, mapState.viewport?.size)))
    }
    LaunchedEffect(directionsState?.transitFocus?.tapCount) {
        val dir = directions ?: return@LaunchedEffect
        val open = directionsState ?: return@LaunchedEffect
        val focus = open.transitFocusToMoveTo ?: return@LaunchedEffect
        dir.mapMovedToTransitFocus(focus.tapCount)
        when (focus) {
            is TransitMapFocus.Stop -> {
                mapState.moveToStep(moves, focus.point, pageRoomsOf(open.placeUri))
            }

            is TransitMapFocus.Leg -> {
                val b = focus.bounds
                val spanLat = b.north - b.south
                val spanLon = b.east - b.west
                if (spanLat < 0.0005 && spanLon < 0.0005 && focus.fallbackPoint != null) {
                    mapState.moveToStep(moves, focus.fallbackPoint, pageRoomsOf(open.placeUri))
                } else {
                    val room = routeRoom(pageRoomsOf(open.placeUri))
                    if (dir.directions.value
                            ?.transitFocus
                            ?.tapCount != focus.tapCount
                    ) {
                        return@LaunchedEffect
                    }
                    moves.toFit(b, CameraFit(fitPadding = routeFitPadding(room, mapState.viewport?.size)))
                }
            }
        }
    }
    // The start, any stops, and the place of a route that did not come (too far on foot, no server
    // reached) are brought into the same room once per request (Directions.pointsToFit).
    // Keyed on the request and its answer, not on pointsToFit: marking the points
    // fitted would cancel the move, and a retry failing within its tap leaves the same points.
    LaunchedEffect(directionsState?.request, directionsState?.status) {
        val dir = directions ?: return@LaunchedEffect
        val open = directionsState ?: return@LaunchedEffect
        val points = open.pointsToFit ?: return@LaunchedEffect
        val room = routeRoom(pageRoomsOf(open.placeUri))
        val now = dir.directions.value
        if (now?.request != open.request || now.pointsToFit != points) return@LaunchedEffect
        dir.endsFitted()
        moves.toFit(endsBounds(points), CameraFit(fitPadding = routeFitPadding(room, mapState.viewport?.size)))
    }
    // A step tapped in the route's list: the map moves it into the middle of the map its page leaves
    // in view once the sheet has made room (PlaceSheet lowers it from the top), once per tap
    // (Directions.stepTapToMoveTo), so coming back from Settings keeps the user's pan. Keyed on the
    // taps, not on the tap still to move for: marking it moved would cancel the move. A move cut short
    // (Settings, a rotation) counts as done, as for a search pick.
    LaunchedEffect(directionsState?.stepTaps) {
        val dir = directions ?: return@LaunchedEffect
        val open = directionsState ?: return@LaunchedEffect
        val tap = open.stepTapToMoveTo ?: return@LaunchedEffect
        val step = open.markedStep ?: return@LaunchedEffect
        dir.mapMovedToStep(tap)
        mapState.moveToStep(moves, step.at, pageRoomsOf(open.placeUri))
    }
    val startDirections = directions?.let { rememberStartDirections(it, locationState) }
    val settingsLauncher = rememberSystemSettingsLauncher()
    // Back from the phone's location setting (Turn on location, or the user's own way there): the
    // position is asked for again, as Try again would, instead of the card still saying location is off.
    val directionsNow by rememberUpdatedState(directionsState)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val waiting = directionsNow
        if (startDirections != null && waiting != null && asksAgainOnReturn(waiting.status)) {
            startDirections.again(waiting)
        }
    }
    val openLink = rememberSafeLinkOpener()
    // When a found route gets there if the user leaves now: the clock ticks only while one is planned.
    val clockInstant =
        if (directionsState != null && !directionsState.guiding && (foundRoute != null || foundTransit != null)) {
            val now by remember { minuteClock() }.collectAsStateWithLifecycle(Clock.System.now())
            now
        } else {
            null
        }
    val routeArrival =
        if (foundRoute != null && clockInstant != null) {
            arrivalText(clockInstant.plus(foundRoute.route.seconds.seconds), TimeZone.currentSystemDefault())
        } else {
            null
        }
    val legArrivals =
        if (foundRoute != null && clockInstant != null && foundRoute.route.legs.size > 1) {
            val zone = TimeZone.currentSystemDefault()
            var elapsed = 0.0
            foundRoute.route.legs.map { leg ->
                elapsed += leg.seconds
                arrivalText(clockInstant.plus(elapsed.seconds), zone)
            }
        } else {
            emptyList()
        }
    // Offline mode turned off while a route waits for a connection: the route is asked for again by
    // itself, once the app's clients take requests again. Saved, so the switch on Offline maps or in
    // Settings counts too, when the map comes back.
    var wasOfflineMode by rememberSaveable { mutableStateOf(offlineMode) }
    LaunchedEffect(offlineMode) {
        val again = asksAgainAfterOfflineMode(wasOfflineMode, offlineMode, directions?.directions?.value?.status)
        wasOfflineMode = offlineMode
        if (again) {
            OfflineMode.awaitOff()
            val controller = directions ?: return@LaunchedEffect
            retryAfterOfflineMode(controller, controller.directions.value?.status)
        }
    }
    val directionsUi =
        if (directions != null && directionsState != null && startDirections != null) {
            val routeOpenIn =
                if (openIn != null && foundRoute != null) {
                    val originTarget =
                        if (directionsState.reversed) {
                            LinkTarget(directionsState.place, routeHostPlace?.title, directionsState.placeOsm)
                        } else {
                            directionsState.from?.let { LinkTarget(it.point, it.name, it.osm) }
                        }
                    val destTarget =
                        if (directionsState.reversed) {
                            directionsState.from?.let { LinkTarget(it.point, it.name, it.osm) }
                                ?: directionsState.position?.let { LinkTarget(it, null) }
                        } else {
                            LinkTarget(directionsState.place, routeHostPlace?.title, directionsState.placeOsm)
                        }
                    val waypointTargets = directionsState.stops.map { LinkTarget(it.point, it.name, it.osm) }
                    if (destTarget != null) {
                        openIn.routeActions(originTarget, waypointTargets, destTarget, directionsState.mode.toLinkMode())
                    } else {
                        emptyList()
                    }
                } else {
                    emptyList()
                }
            DirectionsUi(
                directions = directionsState,
                onMode = directions::selectMode,
                onStep = directions::showStep,
                onClose = directions::close,
                onSwap = directions::swap,
                onRetry = {
                    if (directionsState.origin == null) {
                        startDirections.again(directionsState)
                    } else {
                        directions.retry()
                    }
                },
                onOpenSettings =
                    if (settingsLauncher.canOpenApplicationSettings) {
                        { settingsLauncher.openApplicationSettings() }
                    } else {
                        null
                    },
                onTurnOnLocation =
                    if (settingsLauncher.canOpenLocationServicesSettings) {
                        { settingsLauncher.openLocationServicesSettings() }
                    } else {
                        null
                    },
                onChooseOther =
                    startController?.let { controller ->
                        {
                            controller.close()
                            controller.startEditing()
                            onChooseEnd(RouteEndChoice.Other)
                        }
                    },
                onChoosePlace =
                    startController?.let { controller ->
                        {
                            controller.close()
                            controller.startEditing()
                            onChooseEnd(RouteEndChoice.Place)
                        }
                    },
                onShareGpx = onShareFile,
                arrival = routeArrival,
                offlineMode = offlineMode,
                onTurnOffOfflineMode = onTurnOffOfflineMode,
                onOpenMapData = onOpenMapData,
                onReportMapError = { openLink(ServerDefaults.fixTheMap.url) },
                onAddStop =
                    if (startController != null && directionsState.canAddStop) {
                        {
                            startController.close()
                            startController.startEditing()
                            onChooseEnd(RouteEndChoice.AddStop)
                        }
                    } else {
                        null
                    },
                onReplaceStop =
                    startController?.let { controller ->
                        { index ->
                            controller.close()
                            controller.startEditing()
                            onChooseEnd(RouteEndChoice.ReplaceStop(index))
                        }
                    },
                onRemoveStop = { index ->
                    val stop = directionsState.stops.getOrNull(index)
                    val opening = directionsState.opening
                    val wasReversed = directionsState.reversed
                    val remainingStops = directionsState.stops.filterIndexed { i, _ -> i != index }
                    directions.removeStop(index)
                    if (stop != null) {
                        scope.launch {
                            snackbarHostState.currentSnackbarData?.dismiss()
                            val result =
                                snackbarHostState.showSnackbar(
                                    message = "Removed ${stop.name}",
                                    actionLabel = "Undo",
                                    duration = SnackbarDuration.Short,
                                )
                            val now = directions.directions.value
                            if (result == SnackbarResult.ActionPerformed && now?.opening == opening) {
                                val restoreAt =
                                    when {
                                        now.reversed == wasReversed && now.stops == remainingStops -> index
                                        now.reversed != wasReversed && now.stops == remainingStops.reversed() -> now.stops.size - index
                                        else -> null
                                    }
                                if (restoreAt != null) directions.restoreStop(restoreAt, stop)
                            }
                        }
                    }
                },
                onMoveStop = directions::moveStop,
                onOptimizeStops =
                    if (directionsState.canOptimizeStops) {
                        {
                            val opening = directionsState.opening
                            val wasReversed = directionsState.reversed
                            directions.optimizeStops { previousStops, changed ->
                                val currentNow = directions.directions.value
                                if (currentNow?.opening != opening) return@optimizeStops
                                val optimizedStops = currentNow.stops
                                scope.launch {
                                    snackbarHostState.currentSnackbarData?.dismiss()
                                    if (changed) {
                                        val result =
                                            snackbarHostState.showSnackbar(
                                                message = "Stops reordered",
                                                actionLabel = "Undo",
                                                duration = SnackbarDuration.Short,
                                            )
                                        val after = directions.directions.value
                                        if (result == SnackbarResult.ActionPerformed && after?.opening == opening) {
                                            when {
                                                after.reversed == wasReversed && after.stops == optimizedStops -> {
                                                    directions.setStops(previousStops)
                                                }

                                                after.reversed != wasReversed && after.stops == optimizedStops.reversed() -> {
                                                    directions.setStops(previousStops.reversed())
                                                }
                                            }
                                        }
                                    } else {
                                        snackbarHostState.showSnackbar(
                                            message = "Already in best order",
                                            duration = SnackbarDuration.Short,
                                        )
                                    }
                                }
                            }
                        }
                    } else {
                        null
                    },
                openIn = routeOpenIn,
                onOpenIn = { action -> openIn?.open?.invoke(action) },
                legArrivals = legArrivals,
                onSelectTransitTrip = directions::selectTransitTrip,
                onOpenTransitTrip = directions::openTransitTrip,
                onCloseTransitTrip = directions::closeTransitTrip,
                onOpenTransitLegRun = directions::openTransitLegRun,
                onCloseTransitRun = directions::closeTransitRun,
                onFocusTransitStop = directions::focusTransitStop,
                onFocusTransitLeg = directions::focusTransitLeg,
                onOpenTransitStopPlace = { stop, mode ->
                    stop.toPlaceRef(mode)?.let { ref ->
                        if (ref.uri == directions.directions.value?.placeUri) directions.close()
                        onOpenPlace(ref)
                    }
                },
                onTransitTime = directions::setTransitTime,
                onEarlierTransit = directions::loadEarlierTransit,
                onLaterTransit = directions::loadLaterTransit,
                transitNow = clockInstant,
                onStart = {
                    val fix = locationState.lastLocation
                    directions.startGuidance(
                        fix?.position?.let { GeoPoint(it.latitude, it.longitude) },
                        fix?.horizontalAccuracy?.inMeters,
                        fix?.measuredAt,
                    )
                },
            )
        } else {
            null
        }
    return MapDirectionsState(startDirections, directionsUi)
}

@Composable
private fun rememberOpenTrackUi(
    track: OpenTrack?,
    onCloseTrack: () -> Unit,
    onShareTrack: (() -> Unit)?,
    trackSaved: Boolean,
    onSaveTrack: (() -> Unit)?,
    placeOpen: Boolean,
    searchOpen: Boolean,
    mapTaken: Boolean,
    hasPlacePage: Boolean,
    trackMark: TrackMarkAt?,
    onTrackMarkChange: (TrackMarkAt?) -> Unit,
    onCardPlacedFor: (Long) -> Unit,
    cardCover: () -> Dp?,
    startDirections: StartDirections?,
    openTapped: (PlaceRef) -> Unit,
    mapState: MapState,
    moves: CameraMoves,
): PlacePageSlot? {
    // The track's card shows on a map with no place, search, guidance or area picker open on it.
    val trackCard =
        track?.takeIf {
            showsTrackCard(
                placeOpen = placeOpen,
                searchOpen = searchOpen,
                mapTaken = mapTaken,
            )
        }
    // The track's sheet, at the stop it rests at (per opening), and whether it is on the screen: Back
    // slides it out first, and the track closes once it is off.
    var trackStop by rememberSaveable(trackCard?.openedAt) { mutableStateOf(SheetStop.Lowest) }
    var trackSheetShown by remember { mutableStateOf(false) }
    SystemBack(enabled = trackCard != null) { if (trackSheetShown) trackStop = SheetStop.Hidden else onCloseTrack() }
    // A place, a search or directions over the track take its mark away with its card.
    val trackCardShown = trackCard != null
    LaunchedEffect(trackCardShown) { onTrackMarkChange(keptTrackMark(trackMark, trackCardShown)) }
    // A mark the profile moves out of the map left in view pans the map to it, as OsmAnd's track chart does.
    val openTrack by rememberUpdatedState(track)
    val currentTrackMark by rememberUpdatedState(trackMark)
    LaunchedEffect(mapState) {
        keepTrackMarkInView(snapshotFlow { trackMarkPoint(openTrack, currentTrackMark) }, mapState.keepInViewMap(moves), cardCover)
    }
    return trackCard?.takeIf { !hasPlacePage }?.let { open ->
        val toStart = trackStartDirections(open, startDirections, openTapped)
        val mark = trackMark?.takeIf { it.openedAt == open.openedAt }?.fraction
        val onMark = { at: Double -> onTrackMarkChange(TrackMarkAt(open.openedAt, at)) }
        PlacePageSlot(
            full = false,
            sheet = { frame ->
                DisposableEffect(Unit) {
                    trackSheetShown = true
                    onDispose { trackSheetShown = false }
                }
                // A sheet of its own per opening, so its placing tells the fit that the cover
                // measured is this track's.
                key(open.openedAt) {
                    TrackSheet(
                        open,
                        stop = trackStop,
                        onStopChange = { trackStop = it },
                        onClosed = onCloseTrack,
                        frame = frame,
                        sheetModifier = Modifier.onPlaced { onCardPlacedFor(open.openedAt) },
                        onShare = onShareTrack,
                        saved = trackSaved,
                        onSave = onSaveTrack,
                        onDirectionsToStart = toStart,
                        profileMark = mark,
                        onProfileMark = onMark,
                    )
                }
            },
            panel = { modifier ->
                TrackPanel(
                    open,
                    onClose = onCloseTrack,
                    modifier = modifier.onPlaced { onCardPlacedFor(open.openedAt) },
                    onShare = onShareTrack,
                    saved = trackSaved,
                    onSave = onSaveTrack,
                    onDirectionsToStart = toStart,
                    profileMark = mark,
                    onProfileMark = onMark,
                )
            },
        )
    }
}

private fun mapControlsUi(
    connected: Boolean,
    snackbarHostState: SnackbarHostState,
    scope: kotlinx.coroutines.CoroutineScope,
    zoomButtons: Boolean,
    moves: CameraMoves,
    mapState: MapState,
): MapControlsUi =
    MapControlsUi(
        connected = connected,
        onOfflineIcon = { scope.launch { snackbarHostState.showOnly(NO_CONNECTION_TEXT) } },
        zoomButtons = zoomButtons,
        onZoomIn = { scope.launch { moves.zoomBy(1.0) } },
        onZoomOut = { scope.launch { moves.zoomBy(-1.0) } },
        following = moves.following,
        bearing = { mapState.cameraPosition.bearing.toFloat() },
        onNorthUp = { scope.launch { moves.northUp() } },
        scaleBar = {
            val scaleMeasures = scaleBarMeasures(currentDistanceUnit)
            DisappearingScaleBar(
                metersPerDp = { mapState.viewport?.metersPerDpAtCenter ?: 0.0 },
                zoom = { mapState.cameraPosition.zoom },
                measures = scaleMeasures,
                visibilityDuration = SCALE_BAR_SHOWN,
                enterTransition = fadeIn(Motion.effects()),
                exitTransition = fadeOut(Motion.effects()),
            )
        },
    )

internal fun scaleBarMeasures(unit: DistanceUnit): ScaleBarMeasures =
    when (unit) {
        DistanceUnit.Kilometres -> ScaleBarMeasures(ScaleBarMeasure.Metric)
        DistanceUnit.MilesFeet -> ScaleBarMeasures(ScaleBarMeasure.FeetAndMiles)
        DistanceUnit.MilesYards -> ScaleBarMeasures(ScaleBarMeasure.YardsAndMiles)
    }

/**
 * The style list the map draws from: dark or light as the app's theme ([isAppDark], the user's
 * Settings > Theme, the phone's own by default), like the controls over the map.
 */
@Composable
@ReadOnlyComposable
fun mapStylesShown(servers: ServerLists): List<ServerEntry> = servers.mapStyles(isAppDark)

/** A point as the key its grown pin is remembered by. */
private fun GeoPoint.pinKey(): String = "$lat,$lon"

/**
 * Handles a tap on the empty map: closes an open place sheet/panel when not in route planning,
 * or does nothing.
 */
internal fun closeOnEmptyMapTap(
    placeOpen: Boolean,
    routeOpen: Boolean,
    closePlace: () -> Unit,
): Boolean {
    if (!placeOpen || routeOpen) return false
    closePlace()
    return true
}

@Composable
private fun ReportUserLocation(
    location: GeoPoint?,
    writes: MapWriteConfig?,
) {
    LaunchedEffect(location, writes) { writes?.onUserLocation?.invoke(location) }
}

/**
 * Whether a tap on a map pin or layer opens no place: guidance keeps the map following the user,
 * and an active area or foraging picker holds the map for its frame.
 */
internal fun mapTapBlocked(
    guiding: Boolean,
    pickingArea: Boolean,
): Boolean = guiding || pickingArea

private fun formatCoordLabel(point: GeoPoint): String = "${formatCoordinate(point.lat)}, ${formatCoordinate(point.lon)}"

private fun LinkTravelMode.toRoutingMode(): TravelMode =
    when (this) {
        LinkTravelMode.Driving -> TravelMode.Car
        LinkTravelMode.Walking -> TravelMode.Walk
        LinkTravelMode.Cycling -> TravelMode.Bike
        LinkTravelMode.Transit -> TravelMode.Transit
    }

private fun TravelMode.toLinkMode(): LinkTravelMode =
    when (this) {
        TravelMode.Car -> LinkTravelMode.Driving
        TravelMode.Walk -> LinkTravelMode.Walking
        TravelMode.Bike -> LinkTravelMode.Cycling
        TravelMode.Transit -> LinkTravelMode.Transit
    }
