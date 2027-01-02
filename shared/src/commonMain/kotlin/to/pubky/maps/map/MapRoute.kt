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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.text.intl.Locale
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.coroutineScope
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
import kotlinx.coroutines.withContext
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toLocalDateTime
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import org.maplibre.compose.camera.CameraFit
import org.maplibre.compose.camera.CameraMoveReason
import org.maplibre.compose.camera.CameraPosition
import org.maplibre.compose.camera.CameraUpdate
import org.maplibre.compose.expressions.dsl.const
import org.maplibre.compose.layers.LocationIndicatorDefaults
import org.maplibre.compose.layers.LocationIndicatorLayer
import org.maplibre.compose.location.LocationMeasurement
import org.maplibre.compose.location.LocationPermission
import org.maplibre.compose.location.LocationState
import org.maplibre.compose.location.LocationTrackingStatus
import org.maplibre.compose.location.rememberDefaultLocationProvider
import org.maplibre.compose.location.rememberLocationState
import org.maplibre.compose.location.rememberSystemSettingsLauncher
import org.maplibre.compose.map.MapState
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
import org.maplibre.spatialk.units.Bearing
import org.maplibre.spatialk.units.extensions.degrees
import org.maplibre.spatialk.units.extensions.inMeters
import org.maplibre.spatialk.units.extensions.meters
import to.pubky.maps.account.AccountUser
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.LAYER_ZOOM_TARGET_EPS
import to.pubky.maps.config.LookUpSite
import to.pubky.maps.config.MapDetail
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapTheme
import to.pubky.maps.config.MapType
import to.pubky.maps.config.SATELLITE_REGIONAL_DECLARE_MIN_ZOOM
import to.pubky.maps.config.SatelliteLayerWindow
import to.pubky.maps.config.SatelliteViewBounds
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.ServerEntry
import to.pubky.maps.config.ServerLists
import to.pubky.maps.config.Service
import to.pubky.maps.config.VehicleProfile
import to.pubky.maps.config.fallbackSatelliteViewBox
import to.pubky.maps.config.nextSatelliteLayerWindow
import to.pubky.maps.config.reaches
import to.pubky.maps.config.satelliteCreditsOf
import to.pubky.maps.config.showNoSharperImageryNote
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.links.LinkProvider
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
import to.pubky.maps.offline.regions.RegionBoundaries
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.offline.regions.RegionQuestionDialogs
import to.pubky.maps.offline.regions.RegionRow
import to.pubky.maps.offline.regions.RegionRowState
import to.pubky.maps.offline.regions.RegionTree
import to.pubky.maps.offline.regions.Regions
import to.pubky.maps.offline.regions.RegionsState
import to.pubky.maps.offline.regions.RegionsUi
import to.pubky.maps.offline.regions.regionNotice
import to.pubky.maps.offline.regions.regionsStyle
import to.pubky.maps.offline.regions.rememberRegionQuestions
import to.pubky.maps.offline.wholeAreaBounds
import to.pubky.maps.osm.NoteTarget
import to.pubky.maps.osm.OsmEditTarget
import to.pubky.maps.place.BitcoinLayerState
import to.pubky.maps.place.BitcoinPlace
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.DepartureRunUi
import to.pubky.maps.place.DepartureTapKey
import to.pubky.maps.place.DeparturesState
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingFindCell
import to.pubky.maps.place.ForagingFindLayer
import to.pubky.maps.place.ForagingFindsState
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingForestLayerState
import to.pubky.maps.place.ForagingLayerState
import to.pubky.maps.place.ForestSummary
import to.pubky.maps.place.GeoBox
import to.pubky.maps.place.LiveChargerStatus
import to.pubky.maps.place.MotorhomeLayerState
import to.pubky.maps.place.MotorhomePlace
import to.pubky.maps.place.OpenInApps
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.place.PlacePageActions
import to.pubky.maps.place.PlacePageContext
import to.pubky.maps.place.PlacePageController
import to.pubky.maps.place.PlacePageState
import to.pubky.maps.place.PlacePanel
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.place.PlaceServices
import to.pubky.maps.place.PlaceSheet
import to.pubky.maps.place.PlaceSource
import to.pubky.maps.place.PlaceTimeZones
import to.pubky.maps.place.StreetPhotoLayerState
import to.pubky.maps.place.StreetPhotoTiles
import to.pubky.maps.place.StreetViewStart
import to.pubky.maps.place.TrailConditionsLayerState
import to.pubky.maps.place.TrailWay
import to.pubky.maps.place.TransitOverpassCell
import to.pubky.maps.place.TransitOverpassLayerState
import to.pubky.maps.place.VeganLayerState
import to.pubky.maps.place.VeganPlace
import to.pubky.maps.place.WheelchairLayerState
import to.pubky.maps.place.WheelchairPlace
import to.pubky.maps.place.foragingCellOf
import to.pubky.maps.place.foragingFindCellOf
import to.pubky.maps.place.formatCoordinate
import to.pubky.maps.place.httpLink
import to.pubky.maps.place.ownLinks
import to.pubky.maps.place.placeActionPoint
import to.pubky.maps.place.placePageNow
import to.pubky.maps.place.placeWriteActions
import to.pubky.maps.place.summarizeForests
import to.pubky.maps.place.title
import to.pubky.maps.place.writeTarget
import to.pubky.maps.routes.SavedRouteMessage
import to.pubky.maps.routing.Directions
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.routing.DirectionsUi
import to.pubky.maps.routing.EmissionZone
import to.pubky.maps.routing.EmissionZoneStore
import to.pubky.maps.routing.GuidanceBackground
import to.pubky.maps.routing.KeptRoute
import to.pubky.maps.routing.KeptRouteState
import to.pubky.maps.routing.LastRouteStore
import to.pubky.maps.routing.LocalRouteOptions
import to.pubky.maps.routing.MapEmissionZoneDetail
import to.pubky.maps.routing.RoutePanel
import to.pubky.maps.routing.RouteStart
import to.pubky.maps.routing.RouteStatus
import to.pubky.maps.routing.RouteStop
import to.pubky.maps.routing.TransitMapFocus
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.VoiceQueryInput
import to.pubky.maps.routing.blockedDestinationZones
import to.pubky.maps.routing.hasBlockedDestinationZone
import to.pubky.maps.routing.isPointInsideZones
import to.pubky.maps.routing.parkAndRideSearchArea
import to.pubky.maps.routing.reversedThroughPoints
import to.pubky.maps.routing.throughPointsForNewPlace
import to.pubky.maps.search.AlongRouteState
import to.pubky.maps.search.CATEGORY_MARKS_MIN_ZOOM
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchArea
import to.pubky.maps.search.SearchController
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchResult
import to.pubky.maps.search.SearchServices
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.search.distanceText
import to.pubky.maps.search.marksTooFarForZoom
import to.pubky.maps.search.notListed
import to.pubky.maps.search.pointsToFit
import to.pubky.maps.search.rowsTellTime
import to.pubky.maps.settings.TypedPostsGrant
import to.pubky.maps.status.ServicePart
import to.pubky.maps.tracks.OpenTrack
import to.pubky.maps.tracks.SharedFile
import to.pubky.maps.tracks.Track
import to.pubky.maps.tracks.TrackPanel
import to.pubky.maps.tracks.TrackSheet
import to.pubky.maps.tracks.shownProfile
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
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.ui.sidePanelWidth
import to.pubky.maps.update.AvailableUpdate
import to.pubky.maps.write.OwnData
import to.pubky.maps.write.PhotoInput
import to.pubky.maps.write.PlaceComposerSheet
import to.pubky.maps.write.WriteController
import to.pubky.maps.write.WriteIntent
import to.pubky.maps.write.WriteTarget
import to.pubky.maps.write.rememberPlaceComposerState
import to.pubky.maps.write.roundedSpot
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.pow
import kotlin.time.Clock
import kotlin.time.Duration
import kotlin.time.Duration.Companion.seconds
import kotlin.time.Instant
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

/**
 * The sources of the rows [state] lists, for Map data and the line under the results: Photon for
 * its rows (also a recent Photon place), the map's credits for rows from the map's own data
 * ([SearchResult.fromMapData]), OpenStreetMap for other OpenStreetMap rows (Overpass, Pinakes, a
 * recent map place), Overture, the fuel price feeds and live charger feeds for theirs. Rows from a
 * downloaded region listed while Photon still loads so credit the map, not the search server. A
 * feed's own credit counts only as [feedCredit] accepts it; a fuel feed's refused one, a recent fuel
 * station without prices and a recent live charger without status take their servers' credits. With
 * no row yet: the search server, or the map's credits when only the downloaded maps answered.
 */
internal fun searchCredits(
    servers: ServerLists,
    state: SearchState,
): List<AttributionLink> {
    val rows = state.listed
    if (rows.isEmpty()) {
        val offlineOnly = state.offlineMaps == SourceState.Answered && state.photon == SourceState.Unreachable
        return if (offlineOnly) servers.mapAttribution() else servers.searchAttribution()
    }
    return rowCredits(servers, rows)
}

internal fun rowCredits(
    servers: ServerLists,
    rows: List<SearchResult>,
): List<AttributionLink> {
    val chargerStatuses = rows.mapNotNull { it.chargerStatus }
    val fromPhoton: (SearchResult) -> Boolean = { it.photonRank != null || it.place.source == PlaceSource.Photon }
    return buildList {
        if (rows.any(fromPhoton)) addAll(servers.searchAttribution())
        if (rows.any { it.fromMapData }) addAll(servers.mapAttribution())
        if (rows.any { !fromPhoton(it) && !it.fromMapData && (it.place.osm != null || it.place.source == PlaceSource.Map) }) {
            add(ServerDefaults.openStreetMap)
        }
        if (rows.any { it.place.source == PlaceSource.Overture }) addAll(ServerDefaults.overtureAttribution)
        addAll(fuelCreditsOf(servers, rows))
        if (chargerStatuses.isNotEmpty() || rows.any { it.place.source == PlaceSource.ChargerStatus }) {
            addAll(
                servers.chargerStatusAttribution().ifEmpty {
                    chargerStatuses.mapNotNull { feedCredit(it.sourceName, it.sourceUrl, chipLabel = it.sourceName) }
                },
            )
        }
    }.distinct()
}

/** Credits for **Map data** while along-route stop pins show on the map during guidance. */
internal fun alongRouteCredits(
    servers: ServerLists,
    state: AlongRouteState,
): List<AttributionLink> {
    if (!state.open || !state.showingResults || state.results.isEmpty()) return emptyList()
    val rows =
        state.results.map { item ->
            val prices = item.fuelPrices ?: item.result.fuelPrices
            if (prices != null && item.result.fuelPrices == null) item.result.copy(fuelPrices = prices) else item.result
        }
    return rowCredits(servers, rows)
}

internal fun fuelCreditsOf(
    servers: ServerLists,
    rows: List<SearchResult>,
): List<AttributionLink> {
    val fuelServers = servers[Service.FuelPrices].flatMap { it.attribution }
    return buildList {
        for (row in rows) {
            val meta = row.fuelPrices?.meta
            val credit = meta?.let { feedCredit(it.sourceName, it.sourceUrl) }
            // A recent fuel station is a row of its place alone, without its prices.
            if (credit != null) {
                add(credit)
            } else if (meta != null || row.place.source == PlaceSource.FuelPrice) {
                addAll(fuelServers)
            }
        }
    }.distinct()
}

/** The search pins drawn on the map for [state]: its results plus a tapped result when outside [SearchState.results]. */
internal fun pinnedSearchResults(state: SearchState): List<SearchResult> =
    state.selected?.takeIf { notListed(it, state.results) }?.let { state.results + it } ?: state.results

/**
 * Credits for **Map data** while search pins stay on the map: listed-row credits in [SearchMode.Results]
 * together with official fuel-price feed credits for every priced pin drawn on the map across
 * [SearchMode.Results], [SearchMode.Selected], and [SearchMode.Editing].
 */
internal fun mapSearchCredits(
    servers: ServerLists,
    state: SearchState,
): List<AttributionLink> =
    when (state.mode) {
        SearchMode.Idle -> emptyList()
        SearchMode.Results -> (searchCredits(servers, state) + fuelCreditsOf(servers, pinnedSearchResults(state))).distinct()
        SearchMode.Selected, SearchMode.Editing -> fuelCreditsOf(servers, pinnedSearchResults(state))
    }

/**
 * The credit a fuel or charger feed names for itself in its downloaded file, or null when its name
 * is blank or its address is not an `http(s)` link [httpLink] accepts: credit links open only as
 * web pages (docs/SECURITY.md), and a file from a server could name any address.
 */
internal fun feedCredit(
    name: String,
    url: String,
    chipLabel: String? = null,
): AttributionLink? {
    val label = name.trim().ifEmpty { return null }
    val link = httpLink(url) ?: return null
    return AttributionLink(label = label, url = link, chipLabel = chipLabel?.trim()?.ifEmpty { null })
}

/** The map layer id of the user's own blue location dot. */
internal const val USER_LOCATION_LAYER_ID = "user-location"

/** The zoom a tapped route step is shown at: its crossing and the streets' names, as Google Maps shows a step. */
internal const val STEP_ZOOM = 17.0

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
    val busy: Set<ServicePart> = emptySet(),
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
    val hazardSpeedCameras: Boolean = false,
    val hazardPolice: Boolean = false,
    val collectionMap: CollectionMapConfig? = null,
    val onUserLocation: (GeoPoint?) -> Unit = {},
    val onEditOsmPlace: ((OsmEditTarget) -> Unit)? = null,
    /** Opens Add a missing place at a point; `overnight` when it is for a place to sleep ([addsOvernightPlace]). */
    val onAddOsmPlace: ((point: GeoPoint, overnight: Boolean) -> Unit)? = null,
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
    val onShare: ((trimEnds: Boolean) -> Unit)? = null,
    val saved: Boolean = false,
    val onSave: (() -> Unit)? = null,
    val onSelectMode: ((TravelMode) -> Unit)? = null,
    val onReverse: (() -> Unit)? = null,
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
    /** Background guidance service hook (foreground location + ongoing notification + voice). */
    guidanceBackground: GuidanceBackground? = null,
) {
    val dark = isAppDark
    val phone =
        regions.regions
            ?.downloads
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val catalog =
        regions.regions
            ?.catalog
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val boundaries =
        regions.regions
            ?.boundaries
            ?.collectAsStateWithLifecycle()
            ?.value
    // "Without a connection" is one state (net/Connection.kt): the map's styles, the offline icon and the download chip read it.
    val connected = rememberConnected()
    val ui = rememberMapRouteUiState()
    val activeTheme = ui.activeThemeState.value
    // What the Layers panel shows as saved on the normal map, and what the map draws (with a theme open, only its layers draw).
    val persistedLayerChoice = MapLayerChoice(layers.mapType, layers.mapDetails, usable = connected && !regions.offlineMode)
    val layerChoice =
        if (activeTheme == MapTheme.Nature) {
            MapLayerChoice(layers.mapType, setOf(MapDetail.Foraging), usable = connected && !regions.offlineMode)
        } else {
            persistedLayerChoice
        }
    val shownDetails = layerChoice.shownDetails
    val hasRegions = phone != null && (phone.installed.isNotEmpty() || phone.world != null)
    val onlineStyles = mapStylesShown(servers)
    val activeStyleUrls = remember(onlineStyles) { onlineStyles.mapTo(HashSet()) { it.url } }
    // The custom areas on the phone whose map is whole: their map is the online style's kept copy, from
    // MapLibre's database ([complete]: an update, also a paused one, keeps the area). A first download
    // still running, paused or stopped would draw with holes, and an area whose style server was
    // removed from settings has no configured style for this theme.
    val areas = wholeAreaBounds(offline?.state?.collectAsStateWithLifecycle()?.value, activeStyleUrls)
    // Where the camera rests (longitude, latitude, zoom, visible bounds): the start view until the map has moved.
    val restState = remember { mutableStateOf(if (startView == null) null else MapRestView(startView.lon, startView.lat, startView.zoom)) }
    var rest by restState
    val areaInView = customAreaInView(rest, areas, hasRegions)
    val sources =
        mapStyleList(
            onlineStyles,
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
    val tappedState = ui.tappedState
    var tapped by tappedState
    // The place whose sheet hosts the open route, so browsing another place can return to it.
    val routeHostPlaceState = ui.routeHostPlaceState
    var routeHostPlace by routeHostPlaceState
    val choosingEndState = ui.choosingEndState
    var choosingEnd by choosingEndState
    val pickingMapEndState = ui.pickingMapEndState
    var pickingMapEnd by pickingMapEndState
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
    val linkedShownPlace = shownLinkedPlace(linkedPlace)
    val linkOpening = isLinkedPlaceOpening(linkedPlace, places?.directions != null)
    val currentShownPlace =
        when {
            places == null -> null
            ui.browsingDepartureStopState.value != null -> ui.browsingDepartureStopState.value
            selected != null -> selected.place
            linkOpening -> null
            linkedShownPlace != null -> linkedShownPlace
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
    val distanceUnit = currentDistanceUnit
    val collectionData by rememberUpdatedState(
        remember(writes.collectionMap, own, distanceUnit) {
            shownPlaceListOf(
                writes.collectionMap,
                own ?: to.pubky.maps.write
                    .OwnData(),
                distanceUnit,
            )
        },
    )
    val onCollectionPinSelect = remember { mutableStateOf<(CollectionMapPlace) -> Unit>({}) }
    val onTransitStopSelect = remember { mutableStateOf<(TransitVectorStop) -> Unit>({}) }
    var clusterTarget by remember { mutableStateOf<ClusterTap?>(null) }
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
    val routeDisplay = rememberRouteLineDisplay(directionsState)
    val routePoints by rememberUpdatedState(routeDisplay?.points)
    val routeAlternatives by rememberUpdatedState(routeDisplay?.alternatives.orEmpty())
    val selectedTransit by rememberUpdatedState(directionsState?.shownTransitLine)
    val focusedTransitStop by rememberUpdatedState(directionsState?.focusedTransitStop)
    val departureRun by rememberUpdatedState(
        places
            ?.departures
            ?.runState
            ?.collectAsStateWithLifecycle()
            ?.value
            ?.takeIf { directionsState == null },
    )
    // The route whose line has drawn in: kept while the map is away (another page, a turned phone), so
    // the line of a route still open stands whole when the map comes back.
    var drawnRoute by rememberSaveable { mutableStateOf<String?>(null) }
    val routeKey by rememberUpdatedState(routeDisplay?.key)
    val markedStep by rememberUpdatedState(directionsState?.markedStep?.at)
    val visibleStops by rememberUpdatedState(visibleRouteStops(directionsState))
    val routeStart by rememberUpdatedState(directionsState?.from?.point)
    // While a route guides the user, tapping a place opens an "Add stop" card over the bar instead
    // of closing the active navigation route; panning stops follow-mode until Re-centre is tapped.
    // A place a link opens is asked for, and still ends the guidance.
    val guiding by rememberUpdatedState(directionsState?.guiding == true)
    // While the area picker or foraging square picker is open the map only frames the pick: taps and long-presses open nothing.
    val pickingAreaState = ui.pickingAreaState
    val pickingArea by pickingAreaState
    val shownTrack by rememberUpdatedState(tracks.track?.track)

    // The point marked on the track's elevation profile, on the map too; cleared when its card goes.
    // Read only where it is drawn, so a drag along the profile recomposes the mark, not this screen.
    val trackMarkState = ui.trackMarkState
    var trackMark by trackMarkState
    val openTrack by rememberUpdatedState(tracks.track)
    val savedPinJobState = ui.savedPinJobState
    var savedPinJob by savedPinJobState
    val currentLinkedPlace by rememberUpdatedState(linkedPlace)
    LaunchedEffect(linkedPlace.generation) { savedPinJob?.cancel() }
    val onMapRoutePickState = ui.onMapRoutePickState
    var onMapRoutePick by onMapRoutePickState
    val guidedTappedPlaceState = ui.guidedTappedPlaceState
    var guidedTappedPlace by guidedTappedPlaceState
    val transitGuiding by rememberUpdatedState(directionsState?.guiding == true && directionsState.mode == TravelMode.Transit)

    fun openMapPlace(place: PlaceRef) {
        val pickHandler = onMapRoutePick
        if (pickHandler != null && place.point != null) {
            pickHandler(place)
            return
        }
        savedPinJob?.cancel()
        ui.tappedTransitRouteState.value = null
        ui.tappedTransitRouteDetailsState.value = null
        ui.focusedTransitVectorStopState.value = null
        ui.transitRouteSheetStopState.value = null
        clearDepartureRunNavigation(ui, places?.departures)
        search?.controller?.close()
        links.onClosePlace()
        tapped = place
    }

    fun openTapped(place: PlaceRef) {
        if (ui.mapTapsBlocked || ui.alongRouteOpenState.value) return
        if (guiding) {
            if (!transitGuiding && place.point != null) {
                guidedTappedPlace = place
            }
            return
        }
        openMapPlace(place)
    }

    val foraging =
        rememberForagingMapState(
            places = places,
            servers = servers,
            shownDetails = shownDetails,
            guiding = { guiding },
            onPrepareOpen = {
                clearDepartureRunNavigation(ui, places?.departures)
                search?.controller?.close()
                links.onClosePlace()
                tapped = null
                if (ui.activeThemeState.value == MapTheme.Nature && ui.themeSheetStopState.value == SheetStop.Lowest) {
                    ui.themeSheetStopState.value = SheetStop.Half
                }
            },
        )

    fun openTheme(theme: MapTheme) {
        clearDepartureRunNavigation(ui, places?.departures)
        search?.controller?.close()
        links.onClosePlace()
        tapped = null
        ui.selectedEmissionZoneState.value = null
        ui.tappedTransitRouteState.value = null
        ui.tappedTransitRouteDetailsState.value = null
        ui.focusedTransitVectorStopState.value = null
        ui.transitRouteSheetStopState.value = null
        ui.choosingEndState.value = null
        ui.pickingMapEndState.value = null
        ui.pickingSpotState.value = false
        foraging.clearSelection()
        ui.themeSheetStopState.value = SheetStop.Lowest
        ui.activeThemeState.value = theme
    }
    val transitVector =
        rememberTransitVectorMapState(
            regions = regions.regions,
            phone = phone,
            catalog = catalog,
            boundaries = boundaries,
            restView = rest?.view?.let { viewBox(it.west, it.south, it.east, it.north) },
            startView = startView,
            servers = servers,
            layerChoice = layerChoice,
            health = places?.health,
            transitReloadTokenState = ui.transitReloadTokenState,
        )
    val transitOn = MapDetail.Transit in shownDetails
    val vehicle = LocalRouteOptions.current?.vehicle ?: VehicleProfile.Default
    val hasEmissionClass = showsEmissionZonesToggle(vehicle)
    val emissionZonesOn = MapDetail.EmissionZones in shownDetails
    LaunchedEffect(emissionZonesOn) {
        if (emissionZonesOn) {
            launch { EmissionZoneStore.ensureLoaded() }
            launch { PlaceTimeZones.ensureLoaded() }
        }
    }
    val emissionZonesVersion by EmissionZoneStore.version.collectAsStateWithLifecycle()
    val timeZonesVersion by PlaceTimeZones.version.collectAsStateWithLifecycle()
    val emissionZonesLoaded = remember(emissionZonesVersion) { EmissionZoneStore.isLoaded }
    val emissionZones =
        remember(emissionZonesVersion, emissionZonesOn) { if (emissionZonesOn) EmissionZoneStore.currentZones() else emptyList() }
    val emissionZoneNow = rememberEmissionZonesClock(emissionZonesOn)
    val emissionZoneMapData = rememberEmissionZoneMapData(emissionZones, vehicle, timeZonesVersion, emissionZoneNow)
    val detailLayers =
        rememberMapDetailLayers(
            places = places,
            servers = servers,
            layerChoice = layerChoice,
            persistedLayerChoice = persistedLayerChoice,
            activeTheme = activeTheme,
            onOpenTheme = ::openTheme,
            currentStyleUrl = fallback.current?.url,
            foraging = foraging,
            hasEmissionClass = hasEmissionClass,
            emissionZonesLoaded = emissionZonesLoaded,
            emissionZones = emissionZones,
            emissionZoneMapData = emissionZoneMapData,
            layers = layers,
            transitVectorActive = transitVector.active,
            customTransitServer = transitVector.customTransitServer,
            transitCatalogPending = transitVector.catalogPending,
            transitVectorDrawn = ui.transitVectorDrawnState.value == true,
            transitVectorRemoteFailed = transitVector.remoteFailed,
            onRetryTransit = transitVector.onRetry,
        )
    val transitOverpassDrawn =
        transitOn &&
            !transitVector.active &&
            !transitVector.customTransitServer &&
            !transitVector.catalogPending &&
            detailLayers.transitOverpassCollections.value?.isEmpty == false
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
                        includeRegional = initialCam.zoom reaches SATELLITE_REGIONAL_DECLARE_MIN_ZOOM,
                    )
                } else {
                    null
                },
            )
        }
    val styleLayersInput =
        MapStyleLayersInput(
            servers = servers,
            dark = dark,
            detailLayers = detailLayers,
            satelliteWindow = satelliteWindow,
            poiTiles = poiTiles,
            guiding = guiding,
            transitGuiding = transitGuiding,
            mapTapsBlocked = ui.mapTapsBlocked,
            pickingSpot = ui.pickingSpotState.value,
            alongRouteOpen = ui.alongRouteOpenState.value,
            locationState = locationState,
            foraging = foraging,
            emissionZoneMapData = emissionZoneMapData,
            places = places,
            writes = writes,
            scope = scope,
            currentLinkedPlace = { currentLinkedPlace },
            savedPinJob = savedPinJobState,
            openTapped = ::openTapped,
            routes =
                MapStyleRouteState(
                    shownTrack = shownTrack.takeUnless { guiding && directionsState?.isSavedRoute == true },
                    openTrack = openTrack,
                    trackMark = trackMark,
                    routePoints = routePoints,
                    drawnRoute = drawnRoute,
                    onDrawnRouteChange = { drawnRoute = it },
                    routeKey = routeKey,
                    alternativeRoutes = if (guiding) emptyList() else routeAlternatives,
                    onSelectAlternative =
                        if (guiding || ui.mapTapsBlocked || onMapRoutePick != null || ui.alongRouteOpenState.value) {
                            null
                        } else {
                            { index -> directions?.selectAlternative(index) }
                        },
                    selectedTransit = selectedTransit,
                    focusedTransitStop = focusedTransitStop,
                    departureRun = departureRun,
                    onSelectDepartureStop = { stop -> places?.departures?.focusRunStop(stop) },
                    routeStart = routeStart,
                    visibleStops = visibleStops,
                    throughPoints = visibleThroughPoints(directionsState, ui.routeDragActiveState.value?.editingIndex),
                    cameras = routeCameraMarks(directionsState),
                    markedStep = markedStep,
                    estimatedLocation = estimatedLocationOf(directionsState),
                    transitVectorActive = transitVector.active && transitOn && !transitVector.remoteFailed,
                    transitOverpassCollections =
                        if (transitOverpassDrawn) detailLayers.transitOverpassCollections.value else null,
                    transitReloadToken = transitVector.reloadToken,
                    tappedTransitRoute = ui.tappedTransitRouteState.value,
                    tappedTransitRouteDetails = ui.tappedTransitRouteDetailsState.value,
                    focusedTransitVectorStop = ui.focusedTransitVectorStopState.value,
                    onSelectTransitStop = { onTransitStopSelect.value(it) },
                ),
            pins =
                MapStylePinState(
                    pubkyPlaces = pubkyPlaces,
                    shownDetails = shownDetails,
                    savedPins = savedPins,
                    collectionData = collectionData,
                    onCollectionPinSelect = { onCollectionPinSelect.value(it) },
                    pinnedPoint = pinnedPoint,
                    grownPin = grownPin,
                    onGrownPinChange = { grownPin = it },
                    search = search,
                    searchPins = searchPins,
                    pinsUnderPage = pinsUnderPage,
                    onClusterTarget = { clusterTarget = it },
                    alongRoutePins = ui.alongRoutePinsState,
                    mapFuelPins = ui.mapFuelOverlayState,
                ),
        )
    val mapState =
        rememberMapState(
            baseStyle = styleRetry.current?.let { BaseStyle.Uri(it.url) } ?: BaseStyle.Empty,
            // Read once: later views are kept by the map's own saved state (rotation, Settings).
            initialCameraPosition = rememberInitialCamera(startView),
        ) {
            MapStyleLayers(styleLayersInput)
        }

    val moves = rememberCameraMoves(mapState)
    ClusterImageResolverEffect(mapState)
    // The compass shows while the map is turned or tilted.
    val chrome = rememberMapChromeState()
    val snackbarHostState = remember { SnackbarHostState() }
    val myLocation = rememberMyLocationAction(locationState, mapState, moves, snackbarHostState)

    MapRouteMapEffects(
        mapState = mapState,
        chrome = chrome,
        poiTiles = poiTiles,
        pubkyPlaces = pubkyPlaces,
        places = places,
        satelliteActive = detailLayers.satelliteActive,
        hideBaseTransitSymbols = (transitVector.active && transitOn && !transitVector.remoteFailed) || transitOverpassDrawn,
        styleRetry = styleRetry,
        onMapDrawn = onMapDrawn,
        onMapRenderStats = layers.onMapRenderStats,
        onViewRested = onViewRested,
        links = links,
        tracks = tracks,
        writeController = writes.controller,
        snackbarHostState = snackbarHostState,
    )
    // A place from a link or a search replaces a tapped one (multi-stop routes set tapped themselves).
    HandleLinkedPlaceEffect(
        linkedPlace = linkedPlace,
        linkOpening = linkOpening,
        fromCollection =
            ui.collectionLinkedGenState.value != null &&
                linkedPlace.generation == ui.collectionLinkedGenState.value &&
                linkedPlace.route == null,
        directions = directions,
        onClearTapped = { tapped = null },
        onNewLink = { clearDepartureRunNavigation(ui, places?.departures) },
    )
    ClusterZoomEffect(
        mapState = mapState,
        tap = clusterTarget,
        onHandled = { clusterTarget = null },
        moves = moves,
    )
    // The Pubky places layer asks Pinakes when the camera rests.
    // Held while the page of typed coordinates or a dropped pin is open and the user has not moved the map (see layerMayAsk).
    val layerHeld = remember { mutableStateOf(false) }
    val heldDetailsPendingMove = remember { mutableStateOf<Set<MapDetail>>(emptySet()) }
    val pinakesServers = remember(servers) { servers[Service.Pinakes].map { it.url } }
    val usableNow by rememberUpdatedState(layerChoice.usable)
    val pinakesServersNow by rememberUpdatedState(pinakesServers)
    LaunchedEffect(places, pubkyPlacesOn) {
        if (places != null && !pubkyPlacesOn) places.layer.hide()
    }
    LaunchedEffect(places, layerChoice.usable) {
        places?.layer?.setOnline(layerChoice.usable)
    }
    LaunchedEffect(places, pinakesServers) {
        places?.layer?.setServers(pinakesServers)
    }
    if (places != null && pubkyPlacesOn) {
        LaunchedEffect(mapState, places) {
            collectRestingViews(
                isCameraMoving = { mapState.isCameraMoving },
                currentView = { mapState.viewport },
                layerHeld = { layerHeld.value },
            ) { viewport ->
                val view =
                    viewBox(
                        viewport.visibleBounds.west,
                        viewport.visibleBounds.south,
                        viewport.visibleBounds.east,
                        viewport.visibleBounds.north,
                    )
                // A view across the antimeridian is left out (no box can say it to Pinakes).
                if (view != null) {
                    places.layer.onCameraIdle(
                        view = view,
                        zoom = viewport.cameraPosition.zoom,
                        online = usableNow,
                        servers = pinakesServersNow,
                    )
                }
            }
        }
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        LaunchedEffect(places, lifecycle) {
            retryUnavailablePinakes(
                layer = places.layer,
                online = snapshotFlow { usableNow },
                started = lifecycle.currentStateFlow.map { it.isAtLeast(Lifecycle.State.STARTED) },
                pinakesRetryAt = places.data::pinakesRetryAt,
            )
        }
    }

    val context =
        MapRouteOverlaysContext(
            servers = servers,
            onOpenYou = onOpenYou,
            you = you,
            updates = updates,
            health = health,
            links = links,
            search = search,
            places = places,
            openIn = openIn,
            writes = writes,
            onReportProblem = onReportProblem,
            onOpenStreetView = onOpenStreetView,
            offline = offline,
            onDownloadStarted = onDownloadStarted,
            voiceGuidance = voiceGuidance,
            onVoiceGuidanceChange = onVoiceGuidanceChange,
            tracks = tracks,
            zoomButtons = zoomButtons,
            regions = regions,
            mushroomPickingBans = mushroomPickingBans,
            onOpenMushroomPickingBans = onOpenMushroomPickingBans,
            onPickRouteBookmark = onPickRouteBookmark,
            voiceQueryInput = voiceQueryInput,
            lastRoute = lastRoute,
            guidanceBackground = guidanceBackground,
            layers = layers,
            startView = startView,
        )
    val map =
        MapRouteMapState(
            scope = scope,
            connected = connected,
            restState = restState,
            areas = areas,
            sources = sources,
            fallback = fallback,
            styleRetry = styleRetry,
            locationState = locationState,
            mapState = mapState,
            moves = moves,
            chrome = chrome,
            snackbarHostState = snackbarHostState,
            myLocation = myLocation,
            layerChoice = layerChoice,
            layerState = layerState,
            pubkyPlaces = pubkyPlaces,
            own = own,
            hasWriteController = writes.controller != null,
            collectionData = collectionData,
            onCollectionPinSelect = onCollectionPinSelect,
            foraging = foraging,
            detailLayers = detailLayers,
            transitVectorActive = transitVector.active,
            transitReloadToken = transitVector.reloadToken,
            transitVectorRemoteFailed = transitVector.remoteFailed,
            onTransitStopSelect = onTransitStopSelect,
            layerHeld = layerHeld,
            heldDetailsPendingMove = heldDetailsPendingMove,
            poiTiles = poiTiles,
            satelliteWindow = satelliteWindow,
            emissionZoneMapData = emissionZoneMapData,
        )
    MapRouteSessionAndOverlays(
        context = context,
        ui = ui,
        map = map,
        shownDetails = shownDetails,
        searchState = searchState,
        selected = selected,
        recents = recents,
        openCardPoint = openCardPoint,
        directions = directions,
        directionsState = directionsState,
        foundRoute = foundRoute,
        foundTransit = foundTransit,
        guiding = guiding,
        transitGuiding = transitGuiding,
        pickedRouteBookmark = pickedRouteBookmark,
        onConsumeRouteBookmark = onConsumeRouteBookmark,
        openTapped = ::openTapped,
        openMapPlace = ::openMapPlace,
        onOpenTheme = ::openTheme,
    )
}

/**
 * Wires search, place selection, route directions, bookmark/map picks and camera focus moves, then
 * hands the active session state to [MapRouteOverlaysAndScreen].
 */
@Composable
private fun MapRouteSessionAndOverlays(
    context: MapRouteOverlaysContext,
    ui: MapRouteUiState,
    map: MapRouteMapState,
    shownDetails: List<MapDetail>,
    searchState: SearchState?,
    selected: SearchResult?,
    recents: List<RecentSearch>,
    openCardPoint: Pair<String, GeoPoint>?,
    directions: DirectionsController?,
    directionsState: Directions?,
    foundRoute: RouteStatus.Found?,
    foundTransit: RouteStatus.TransitFound?,
    guiding: Boolean,
    transitGuiding: Boolean,
    pickedRouteBookmark: Pair<RouteEndChoice, PlaceRef>?,
    onConsumeRouteBookmark: () -> Unit,
    openTapped: (PlaceRef) -> Unit,
    openMapPlace: (PlaceRef) -> Unit,
    onOpenTheme: (MapTheme) -> Unit = {},
) {
    val servers = context.servers
    val links = context.links
    val search = context.search
    val places = context.places
    val writes = context.writes
    val regions = context.regions
    val linkedPlace = links.linkedPlace
    val place = linkedPlace.place
    val mapState = map.mapState
    val moves = map.moves
    val snackbarHostState = map.snackbarHostState
    val scope = map.scope
    var tapped by ui.tappedState
    var routeHostPlace by ui.routeHostPlaceState
    var choosingEnd by ui.choosingEndState
    var pickingMapEnd by ui.pickingMapEndState
    var onMapRoutePick by ui.onMapRoutePickState

    DetailLayersIdleEffects(
        mapState = mapState,
        places = places,
        shownDetails = shownDetails,
        transitOverpassActive =
            !map.transitVectorActive &&
                !map.detailLayers.customTransitServer &&
                !map.detailLayers.transitCatalogPending,
        overpassServers = map.detailLayers.overpassServers,
        online = map.layerChoice.usable,
        layerHeld = map.layerHeld,
    )

    val overnightExtras =
        rememberOvernightSpotExtras(
            searchState = searchState,
            places = places,
            writes = writes,
            offlineMode = regions.offlineMode,
        )
    val mapSearch =
        if (search != null && searchState != null) {
            rememberMapSearch(
                search,
                searchState,
                recents,
                mapState,
                moves,
                map.locationState,
                links.onClosePlace,
                writes.onOpenSaved,
                map.poiTiles.base?.hasCategorySources()
                    ?: if (mapState.style.baseStyle == BaseStyle.Empty) false else null,
                resultsRoom = {
                    ui.uncoveredMapState.value
                        ?.takeIf { it.first == RESULTS_UNCOVERED_KEY }
                        ?.second
                },
                onDirections = { result -> ui.onOvernightDirectionsState.value(result) },
                onNature = { onOpenTheme(MapTheme.Nature) },
            ).copy(
                // Places from the offline maps are the map's own data: its credits name them.
                credits = searchCredits(servers, searchState),
                overnightExtras = overnightExtras,
            )
        } else {
            null
        }
    val linkedShownPlace = shownLinkedPlace(linkedPlace)
    val linkOpening = isLinkedPlaceOpening(linkedPlace, places?.directions != null)
    // Searching closes a tapped place.
    val searchOpen = searchState != null && searchState.mode != SearchMode.Idle
    LaunchedEffect(searchOpen) { if (searchOpen) tapped = null }
    var previousSearchMode by remember { mutableStateOf(searchState?.mode) }
    LaunchedEffect(searchState?.mode) {
        val mode = searchState?.mode
        if (mode == SearchMode.Editing || mode == SearchMode.Results ||
            (previousSearchMode == SearchMode.Selected && mode == SearchMode.Idle)
        ) {
            clearDepartureRunNavigation(ui, places?.departures)
        }
        previousSearchMode = mode
    }
    LaunchedEffect(searchOpen, linkOpening, linkedShownPlace, tapped, guiding, MapDetail.EmissionZones in shownDetails) {
        if (searchOpen || linkOpening || linkedShownPlace != null || tapped != null || guiding ||
            MapDetail.EmissionZones !in shownDetails
        ) {
            ui.selectedEmissionZoneState.value = null
        }
    }
    LaunchedEffect(searchOpen, linkOpening, linkedShownPlace, tapped, guiding) {
        if (searchOpen || linkOpening || linkedShownPlace != null || tapped != null || guiding) {
            map.foraging.clearSelection()
        }
    }

    // The place page: a stop opened from a departure run, else a search pick, else a link, else a tapped one.
    val browsedDepartureStop = ui.browsingDepartureStopState.value
    val shown: ShownPlace? =
        when {
            places == null -> {
                null
            }

            browsedDepartureStop != null -> {
                ShownPlace(
                    browsedDepartureStop,
                    SheetStop.Half,
                    onClose = { popDepartureBackStack(ui, places.departures) },
                )
            }

            selected != null -> {
                ShownPlace(
                    selected.place,
                    SheetStop.Half,
                    onClose = {
                        search?.controller?.closeCard()
                        if (directionsState != null && selected.place.uri != directionsState.placeUri && routeHostPlace != null) {
                            tapped = routeHostPlace
                        }
                    },
                    initialChargerStatus = selected.chargerStatus,
                    chargerStatusResolved = selected.chargerStatusResolved,
                )
            }

            linkOpening -> {
                null
            }

            linkedShownPlace != null -> {
                ShownPlace(
                    linkedShownPlace,
                    SheetStop.Half,
                    onClose = {
                        links.onClosePlace()
                        if (directionsState != null && linkedShownPlace.uri != directionsState.placeUri && routeHostPlace != null) {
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
    SideEffect { map.layerHeld.value = held }
    LaunchedEffect(held, map.layerChoice.details) {
        if (held) {
            map.heldDetailsPendingMove.value = map.layerChoice.details
        } else {
            val remaining = map.heldDetailsPendingMove.value intersect map.layerChoice.details
            if (remaining != map.heldDetailsPendingMove.value) {
                map.heldDetailsPendingMove.value = remaining
            }
        }
    }
    LaunchedEffect(held, mapState) {
        if (!held && map.heldDetailsPendingMove.value.isNotEmpty()) {
            snapshotFlow { mapState.isCameraMoving }.first { it }
            map.heldDetailsPendingMove.value = emptySet()
        }
    }

    // Directions belong to their host place while open: keep them alive while browsing another
    // place (for Add stop), close them if the host closed or another place opened while guiding.
    val shownUri = shown?.place?.uri
    LaunchedEffect(directions, directionsState?.placeUri, shownUri, pickingMapEnd != null, linkOpening, guiding) {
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
        } else if (open.isSavedRoute) {
            directions.close()
        } else if (shownUri == null && !linkOpening && pickingMapEnd == null) {
            directions.close()
        }
    }
    LaunchedEffect(directionsState?.opening) {
        if (directionsState == null) {
            val current = snackbarHostState.currentSnackbarData
            if (shouldDismissSnackbarOnDirectionsClose(current?.visuals?.message)) current?.dismiss()
        }
    }
    val startController = search?.start
    val guidancePageTitle =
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
            guidancePageTitle ?: shown?.place?.title ?: routeHostPlace?.title ?: "the place"
        }
    // The Map data panel: the credits chip opens it, and so does the route sheet's More.
    val mapDataShown = ui.mapDataShown
    val mapDirections =
        rememberMapDirections(
            directions = directions,
            directionsState = directionsState,
            foundRoute = foundRoute,
            foundTransit = foundTransit,
            pageRoomsOf = ui::pageRoomsOf,
            mapState = mapState,
            moves = moves,
            locationState = map.locationState,
            startController = startController,
            onChooseEnd = { choosingEnd = it },
            onOpenMapData = { mapDataShown.value = true },
            onOpenPlace = openTapped,
            onShareFile = links.onShareFile,
            openIn = context.openIn,
            routeHostPlace = routeHostPlace,
            guidancePlaceName = guidancePlaceName,
            guidanceBackground = context.guidanceBackground,
            offlineMode = regions.offlineMode,
            onTurnOffOfflineMode = { regions.onOfflineModeChange(false) },
            snackbarHostState = snackbarHostState,
            scope = scope,
        )
    val startDirections = mapDirections.startDirections
    SideEffect {
        ui.onOvernightDirectionsState.value = { result ->
            search?.controller?.select(result)
            startDirections?.let { start ->
                directionsAction(start, result.place, result.place.point)?.invoke()
            }
        }
    }
    val tracks = context.tracks
    val directionsUi =
        mapDirections.directionsUi?.let { uiModel ->
            tracks.onSaveRoute?.let { saveRoute ->
                uiModel.copy(
                    isRouteSaved = { name -> tracks.isRouteSaved(uiModel.directions, name) },
                    onSaveRoute = { name -> saveRoute(uiModel.directions, name) },
                )
            } ?: uiModel
        }
    KeepLastRouteEffect(
        lastRoute = context.lastRoute,
        directions = directions,
        directionsState = directionsState,
        startDirections = startDirections,
        linkedPlace = linkedPlace,
        tracksOpening = tracks.opening,
        tracksHasTrack = tracks.track != null,
        shown = shown,
        searchOpen = searchOpen,
        tappedState = ui.tappedState,
        routeHostPlaceState = ui.routeHostPlaceState,
    )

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
                        throughPointsForNewPlace(dir.directions.value),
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
        mapState.moveToPlace(
            moves,
            point,
            place.zoom ?: PLACE_ZOOM,
            rooms = ui.roomsOf(place.uri).takeIf { shown?.place?.uri == place.uri },
        )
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
        if (ui.suppressAutoCentreUriState.value == current.uri) {
            ui.suppressAutoCentreUriState.value = null
            centredCardUri = current.uri
            return@LaunchedEffect
        }
        if (centredCardUri == current.uri) return@LaunchedEffect
        centredCardUri = current.uri
        mapState.moveToPlace(moves, point, current.zoom ?: PLACE_ZOOM, rooms = ui.roomsOf(current.uri))
    }
    IncomingLinkedRouteEffect(
        linkedPlace = linkedPlace,
        searchOpen = searchOpen,
        closeSearch = {
            search?.controller?.close()
            search?.start?.close()
        },
        directions = directions,
        ready = startDirections != null,
        geocode = search?.geocodeStop?.let { geocode -> { q -> geocode(q, mapState.searchArea()) } },
        closeLinkedPlace = links.onClosePlace,
        onResolved = { destRef, destPoint, stops, mode ->
            tapped = destRef
            routeHostPlace = destRef
            startDirections?.invoke(destRef.uri, destPoint, destRef.osm, false, stops, mode, true)
        },
        showMessage = { snackbarHostState.showOnly(it) },
    )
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
                    ui.roomsOf(picked.uri).takeIf {
                        shown?.place?.uri ==
                            picked.uri
                    },
            )
        } finally {
            search?.controller?.mapMoved(pick)
        }
    }
    // A place tapped on the map opens its sheet or panel over the map, maybe over the place: once the
    // sheet has opened, a place it hides moves to the middle of the map left in view, as in Google
    // Maps (keepTappedInView). Once per tap and map size (saved, see keptInViewKey); not after the user
    // moved the map or the sheet. Search picks and links move the map themselves (moveToPlace).
    var keptInView by rememberSaveable { mutableStateOf<String?>(null) }
    // The user moved the open place's sheet (a drag, a tap on its handle) since it was tapped.
    var sheetMoved by ui.sheetMovedState
    LaunchedEffect(tapped == null) { if (tapped == null) keptInView = null }
    val tappedShown = tapped?.takeIf { shown?.place?.uri == it.uri }
    LaunchedEffect(tappedShown) {
        val placeItem = tappedShown ?: return@LaunchedEffect
        val point = placeItem.point ?: return@LaunchedEffect
        val pages = places?.pages ?: return@LaunchedEffect
        sheetMoved = false
        keepTappedInView(
            uri = placeItem.uri,
            point = point,
            rooms = ui.roomsOf(placeItem.uri),
            pageDone = pages.state.map { page -> page?.place?.uri == placeItem.uri && page.loading.isEmpty() },
            userMoved =
                snapshotFlow { sheetMoved || (mapState.isCameraMoving && mapState.cameraMoveReason == CameraMoveReason.Gesture) },
            map = mapState.keepInViewMap(moves),
            kept = { keptInView },
            onKept = { keptInView = it },
        )
    }
    MapRouteOverlaysAndScreen(
        context = context,
        ui = ui,
        map = map,
        session =
            MapRouteSessionState(
                searchState = searchState,
                selected = selected,
                mapSearch = mapSearch,
                searchOpen = searchOpen,
                startController = startController,
                directions = directions,
                directionsState = directionsState,
                foundRoute = foundRoute,
                foundTransit = foundTransit,
                guiding = guiding,
                transitGuiding = transitGuiding,
                shown = shown,
                linkedShownPlace = linkedShownPlace,
                linkOpening = linkOpening,
                mapDirections = mapDirections,
                directionsUi = directionsUi,
                openTapped = openTapped,
                openMapPlace = openMapPlace,
            ),
    )
}

@Composable
private fun KeepLastRouteEffect(
    lastRoute: LastRouteStore?,
    directions: DirectionsController?,
    directionsState: Directions?,
    startDirections: StartDirections?,
    linkedPlace: LinkedPlaceState,
    tracksOpening: Boolean,
    tracksHasTrack: Boolean,
    shown: ShownPlace?,
    searchOpen: Boolean,
    tappedState: MutableState<PlaceRef?>,
    routeHostPlaceState: MutableState<PlaceRef?>,
) {
    // Keep the last route with its stops across app restarts, and restore it once on cold start
    // when nothing else (a shared link, a GPX file, an open place or search) took the screen first.
    // Nobody tapped anything yet: a route from the user's position never brings up the permission dialog.
    val keptRouteState = lastRoute?.state?.collectAsStateWithLifecycle()?.value ?: KeptRouteState.Read(null)
    var restoredLastRoute by rememberSaveable { mutableStateOf(false) }
    LaunchedEffect(keptRouteState, directions, startDirections, linkedPlace.opening, tracksOpening) {
        val read = keptRouteState as? KeptRouteState.Read ?: return@LaunchedEffect
        if (restoredLastRoute) return@LaunchedEffect
        val kept = read.route
        if (kept == null) {
            restoredLastRoute = true
            return@LaunchedEffect
        }
        if (directions == null || startDirections == null) return@LaunchedEffect
        if (linkedPlace.opening || tracksOpening) return@LaunchedEffect
        restoredLastRoute = true
        if (shown != null ||
            linkedPlace.place != null ||
            linkedPlace.route != null ||
            tracksHasTrack ||
            searchOpen ||
            directionsState != null
        ) {
            return@LaunchedEffect
        }
        val point = kept.place.point ?: return@LaunchedEffect
        if (kept.from != null) directions.chooseStart(kept.from) else directions.clearStart()
        tappedState.value = kept.place
        routeHostPlaceState.value = kept.place
        startDirections(kept.place.uri, point, kept.place.osm, kept.reversed, kept.stops, kept.mode, false, kept.throughPoints)
    }
    val routeHostPlace = routeHostPlaceState.value
    LaunchedEffect(restoredLastRoute, directionsState, routeHostPlace) {
        if (!restoredLastRoute || lastRoute == null) return@LaunchedEffect
        val open = directionsState?.takeUnless { it.isSavedRoute }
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
            val keptThrough =
                if (open.guiding) {
                    open.throughPoints.drop(open.passedThrough).map {
                        it.copy(legIndex = (it.legIndex - open.reachedStops).coerceIn(0, open.stopsAhead.size))
                    }
                } else {
                    open.throughPoints
                }
            lastRoute.save(
                KeptRoute(
                    place = host,
                    mode = open.mode,
                    reversed = open.reversed,
                    from = open.from,
                    stops = if (open.guiding) open.stopsAhead else open.stops,
                    throughPoints = keptThrough,
                ),
            )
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
internal fun rememberAreaPicker(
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
    hasPoiSources: Boolean? = null,
    resultsRoom: () -> DpRect? = { null },
    onDirections: (SearchResult) -> Unit = {},
    onNature: () -> Unit = {},
): MapSearch {
    val controller = search.controller
    val currentResultsRoom by rememberUpdatedState(resultsRoom)

    SystemBack(enabled = state.mode != SearchMode.Idle) { controller.back() }

    // Search takes the bottom of the screen: a place opened from a link makes way.
    val searching = state.mode != SearchMode.Idle
    LaunchedEffect(searching) { if (searching) onCloseLinkedPlace() }
    val layoutDirection = LocalLayoutDirection.current
    var fittingOvernightResults by remember { mutableStateOf(false) }
    // The results of a search: the map shows those near the area searched, once per search
    // (SearchState.resultsToFit: not again when a slower source adds results, back from a place or
    // from Settings, after the user moved the map).
    SearchResultsFitEffect(
        state = state,
        onFitted = controller::resultsFitted,
        searchArea = { mapState.searchArea() },
        viewportSize = { mapState.viewport?.size },
        fitBounds = { box, size ->
            val room =
                if (state.overnightView) {
                    fittingOvernightResults = true
                    try {
                        openedRoom(snapshotFlow { currentResultsRoom() })
                    } finally {
                        fittingOvernightResults = false
                    }
                } else {
                    null
                }
            moves.toFit(
                BoundingBox(west = box.west, south = box.south, east = box.east, north = box.north),
                CameraFit(fitPadding = resultsFitPadding(size, layoutDirection, overnightView = state.overnightView, room = room)),
            )
        },
    )
    OvernightFocusCameraEffect(
        state = state,
        mapState = mapState,
        moves = moves,
        resultsRoom = currentResultsRoom,
        fittingResults = { fittingOvernightResults },
        onMoved = controller::overnightFocusMoved,
    )

    // A pan or zoom by the user while search is open: the results then offer "Search this area".
    // Each step of the gesture's move counts, so a fling still gliding after a tap on the offer
    // offers it again for where the map comes to rest.
    LaunchedEffect(controller, mapState) {
        snapshotFlow { mapState.cameraPosition.takeIf { mapState.isCameraMoving && mapState.cameraMoveReason == CameraMoveReason.Gesture } }
            .filterNotNull()
            .collect { controller.mapMovedByUser() }
    }

    // Whether the map is too far out for the base map's tiles to hold the places of a kind: the
    // results' line then says to zoom in rather than that the map marks them. Only crossing zoom 14
    // is passed on.
    LaunchedEffect(controller, mapState) {
        snapshotFlow { marksTooFarForZoom(mapState.cameraPosition.zoom) }
            .collect { tooFar ->
                controller.mapZoomed(if (tooFar) CATEGORY_MARKS_MIN_ZOOM - 1.0 else CATEGORY_MARKS_MIN_ZOOM)
            }
    }

    // The places a search for a kind of place marks in the area searched, listed under its results.
    ListCategoryMarks(controller, state, mapState, hasPoiSources = hasPoiSources)

    val userLocation = locationState.lastLocation?.position?.let { GeoPoint(it.latitude, it.longitude) }
    val scope = rememberCoroutineScope()
    val actions =
        remember(controller, search.recents, mapState, moves, onOpenSaved, hasPoiSources, layoutDirection, onNature) {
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
                onChargerPlugChange = controller::setChargerPlug,
                onMinPowerKwChange = controller::setMinPowerKw,
                onAvailableOnlyChange = controller::setAvailableOnly,
                onShowUnknownChargers = controller::showUnknownChargers,
                onToggleCheapestFuel = controller::toggleCheapestFuel,
                onFuelGradeChange = controller::setFuelGrade,
                onToggleOvernightFilter = controller::toggleOvernightFilter,
                onToggleTagFilter = controller::toggleTagFilter,
                onKind = { controller.searchKind(it, mapState.searchArea()) },
                onEvents = { controller.searchEvents(mapState.searchArea()) },
                onOvernight = { controller.searchOvernight(mapState.searchArea()) },
                onFocusOvernight = controller::focusOvernightResult,
                onClearOvernightFilters = controller::clearOvernightFilters,
                onShowNearestOvernight = controller::showNearestOvernight,
                onDirections = onDirections,
                onNature = onNature,
                onZoomInForMarks =
                    if (hasPoiSources == false) {
                        null
                    } else {
                        { scope.launch { mapState.zoomInForMarks(moves, layoutDirection, currentResultsRoom()) } }
                    },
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

/**
 * Fits the map to a search's results once per search ([SearchState.resultsToFit]), cancelling a
 * running fit only when the user leaves the results or a new search produces results to fit —
 * never when a slower search source adds results to the current search after the fit has started.
 */
@Composable
fun SearchResultsFitEffect(
    state: SearchState,
    onFitted: (String) -> Unit,
    searchArea: () -> SearchArea,
    viewportSize: () -> DpSize?,
    fitBounds: suspend (GeoBox, DpSize?) -> Unit,
) {
    val currentState by rememberUpdatedState(state)
    val currentOnFitted by rememberUpdatedState(onFitted)
    val currentSearchArea by rememberUpdatedState(searchArea)
    val currentViewportSize by rememberUpdatedState(viewportSize)
    val currentFitBounds by rememberUpdatedState(fitBounds)
    val inResults = state.mode == SearchMode.Results && state.resultsAreCurrent
    LaunchedEffect(inResults) {
        if (!inResults) return@LaunchedEffect
        snapshotFlow { currentState.resultsQuery.trim().takeIf { currentState.resultsToFit != null } }
            .filterNotNull()
            .collectLatest {
                val now = currentState
                val results = now.resultsToFit ?: return@collectLatest
                currentOnFitted(now.resultsQuery)
                val near = pointsToFit(results, currentSearchArea())
                if (near.isEmpty()) return@collectLatest
                // A lone result gets a small box around it, so it too lands clear of the sheet or the panel (the
                // fit padding is for this move only; camera padding would stay for every later move).
                val margin = if (near.size == 1) LONE_RESULT_MARGIN_DEGREES else 0.0
                fitBoundingBox(near, marginDegrees = margin)?.let { bounds ->
                    currentFitBounds(
                        GeoBox(west = bounds.west, south = bounds.south, east = bounds.east, north = bounds.north),
                        currentViewportSize(),
                    )
                }
            }
    }
}

/** Under the search bar, plus a pin's height: pins stand above their points. */
private val RESULTS_FIT_TOP = 136.dp

/** Overnight view fallback padding before the card's measured room is reported. */
private val OVERNIGHT_FIT_TOP = 196.dp
private val OVERNIGHT_FIT_BOTTOM = 280.dp

/** About 100 m: the box a lone result is shown in, a street's worth around it. */
private const val LONE_RESULT_MARGIN_DEGREES = 0.001

/**
 * The room around fitted results: beside the panel on a wide screen, above the half-open results
 * sheet on a phone, and under the search bar on both. In the Overnight view, uses the measured [room]
 * left between the filter strip and bottom card (falling back to default padding when unknown).
 */
internal fun resultsFitPadding(
    size: DpSize?,
    direction: LayoutDirection = LayoutDirection.Ltr,
    overnightView: Boolean = false,
    room: DpRect? = null,
): DpPadding =
    when {
        overnightView -> {
            overnightFitPadding(size, room)
        }

        size != null && size.width >= SidePanelMinWidth -> {
            val panel = sidePanelWidth(size.width) + 48.dp
            if (direction == LayoutDirection.Rtl) {
                DpPadding(left = 48.dp, top = RESULTS_FIT_TOP, right = panel, bottom = 120.dp)
            } else {
                DpPadding(left = panel, top = RESULTS_FIT_TOP, right = 48.dp, bottom = 120.dp)
            }
        }

        else -> {
            // Half the screen for the sheet, plus my location and the credits riding on its edge.
            DpPadding(left = 48.dp, top = RESULTS_FIT_TOP, right = 48.dp, bottom = (size?.height ?: 800.dp) / 2 + 120.dp)
        }
    }

private fun overnightFitPadding(
    size: DpSize?,
    room: DpRect?,
): DpPadding {
    if (room == null || size == null) {
        return DpPadding(
            left = 48.dp,
            top = OVERNIGHT_FIT_TOP,
            right = 48.dp,
            bottom = OVERNIGHT_FIT_BOTTOM,
        )
    }
    val side = 48.dp
    val left = maxOf(room.left + side, side)
    val right = maxOf(size.width - room.right + side, side)
    val across = if (left + right >= size.width) (size.width / 4).coerceAtLeast(0.dp) else null
    val wantedTop = maxOf(room.top + 24.dp, RESULTS_FIT_TOP)
    val wantedBottom = (size.height - room.bottom + 24.dp).coerceAtLeast(120.dp)
    val available = (size.height - minOf(size.height / 2, 120.dp)).coerceAtLeast(0.dp)
    val wanted = wantedTop + wantedBottom
    val scale = if (wanted > available && wanted > 0.dp) available / wanted else 1f
    return DpPadding(
        left = across ?: left,
        top = wantedTop * scale,
        right = across ?: right,
        bottom = wantedBottom * scale,
    )
}

/**
 * Tapping the "zoom in to see any on the map" line under a kind of place's empty results: the map
 * zooms slightly past [CATEGORY_MARKS_MIN_ZOOM] so floor-based tiles and [reaches] settle inside the
 * band where its tiles hold every place. On a wide screen it keeps the middle of the map beside the
 * panel ([resultsFitPadding]) in place; on a phone it zooms in place around the screen's middle while
 * that middle stays in view (keeping My location follow mode active), or anchors in the middle of
 * [phoneRoom] when a raised sheet covers the middle and still leaves room above it.
 */
private suspend fun MapState.zoomInForMarks(
    moves: CameraMoves,
    direction: LayoutDirection,
    phoneRoom: DpRect?,
) = zoomInForMarks(
    from = cameraPosition.zoom,
    viewportSize = viewport?.size,
    direction = direction,
    screenToPosition = ::positionFromScreenLocation,
    moves = moves,
    phoneRoom = phoneRoom,
)

internal suspend fun zoomInForMarks(
    from: Double,
    viewportSize: DpSize?,
    direction: LayoutDirection,
    screenToPosition: (DpOffset) -> Position?,
    moves: CameraMoves,
    phoneRoom: DpRect? = null,
) {
    if (from reaches CATEGORY_MARKS_MIN_ZOOM) return
    val to = CATEGORY_MARKS_MIN_ZOOM + LAYER_ZOOM_TARGET_EPS
    val anchor =
        viewportSize?.let { size ->
            if (size.width >= SidePanelMinWidth) {
                val room = resultsFitPadding(size, direction)
                screenToPosition(zoomInCentre(size, room.left, room.top, room.right, room.bottom, from, to))
            } else {
                phoneRoom
                    ?.takeIf { panIntoView(DpOffset(size.width / 2, size.height / 2), it) != null }
                    ?.let { room ->
                        screenToPosition(
                            zoomInCentre(
                                size = size,
                                left = room.left,
                                top = room.top,
                                right = (size.width - room.right).coerceAtLeast(0.dp),
                                bottom = (size.height - room.bottom).coerceAtLeast(0.dp),
                                fromZoom = from,
                                toZoom = to,
                            ),
                        )
                    }
            }
        }
    if (anchor != null) {
        moves.step(CameraUpdate(center = anchor, zoom = to))
    } else {
        moves.zoomBy(to - from)
    }
}

/**
 * Where on the screen of a map of [size] the camera's new centre is for a zoom from [fromZoom] to
 * [toZoom] that keeps the middle of the room left between [left], [top], [right] and [bottom] in
 * place: the screen's middle moves towards it by the share of the view that the zoom keeps.
 */
internal fun zoomInCentre(
    size: DpSize,
    left: Dp,
    top: Dp,
    right: Dp,
    bottom: Dp,
    fromZoom: Double,
    toZoom: Double,
): DpOffset {
    val keep = 2.0.pow(fromZoom - toZoom).toFloat()
    val anchorX = (left + size.width - right) / 2
    val anchorY = (top + size.height - bottom) / 2
    val middleX = size.width / 2
    val middleY = size.height / 2
    return DpOffset(x = anchorX + (middleX - anchorX) * keep, y = anchorY + (middleY - anchorY) * keep)
}

/** How long the camera must rest before the Pubky places layer asks for its area. */
internal const val CAMERA_REST_MS = 400L

/** How far from a tap a point of interest still counts as tapped. */
private val TAP_SLOP = 12.dp

/** The place page open on the map, the stop its sheet opens at, and how it closes. */
class ShownPlace(
    val place: PlaceRef,
    val initialStop: SheetStop,
    val onClose: () -> Unit,
    val provider: LinkProvider? = null,
    val initialChargerStatus: LiveChargerStatus? = null,
    val chargerStatusResolved: Boolean = false,
)

/**
 * The place a tap at [offset] that no layer took opens ([tapTarget]): the nearest of the [highlighted]
 * Pubky places and the base map's points of interest (their OSM elements) at it (of the points of
 * interest, those drawn at the tap's point itself when there are any), or null. Only a highlighted node counts by its own
 * point (Pinakes' point of a way can be far from where the map draws it); a point of interest that is
 * one of the highlights opens that Pubky place.
 */
internal suspend fun MapState.tappedAt(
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
fun rememberPlacePage(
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
    onAddThroughToRoute: ((GeoPoint) -> Unit)? = null,
    onReportProblem: ((NoteTarget) -> Unit)?,
    onEditOsmPlace: ((OsmEditTarget) -> Unit)? = null,
    onAddOsmPlace: ((GeoPoint) -> Unit)? = null,
    onNotHere: (() -> Unit)? = null,
    onOpenStreetView: (StreetViewStart) -> Unit,
    typedPosts: Boolean,
    typedPostsGrant: TypedPostsGrant,
    opening: Boolean,
    offlineMode: Boolean,
    nexusServers: List<String> = emptyList(),
    departureRun: DepartureRunSlotConfig? = null,
    hazardSpeedCameras: Boolean = false,
    hazardPolice: Boolean = false,
    onSheetMoved: () -> Unit,
): PlacePageSlot? {
    val currentPlaceUri by rememberUpdatedState(shown?.place?.uri)
    val composer = rememberPlaceComposerState(shown?.place?.uri)
    LaunchedEffect(composer.open, writes) {
        if (composer.open && composer.maxPhotos == null && writes != null) {
            composer.maxPhotos =
                try {
                    writes.photoLimit()
                } catch (e: CancellationException) {
                    throw e
                } catch (_: Exception) {
                    null
                }
        }
    }
    val launchers =
        photos?.rememberLaunchers { result ->
            if (composer.pickingPlaceUri != currentPlaceUri) return@rememberLaunchers
            composer.onPhotoResult(result)
        }
    LaunchedEffect(shown?.place, shown?.initialChargerStatus, shown?.chargerStatusResolved) {
        val currentShown = shown
        if (currentShown != null) {
            places.pages.open(
                place = currentShown.place,
                initialChargerStatus = currentShown.initialChargerStatus,
                chargerStatusResolved = currentShown.chargerStatusResolved,
            )
        } else {
            places.pages.close()
        }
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
    val pendingPlaceStopRestore = departureRun?.pendingPlaceStopRestore
    LaunchedEffect(pendingPlaceStopRestore, shown?.place?.uri) {
        val placeUri = shown?.place?.uri ?: return@LaunchedEffect
        if (pendingPlaceStopRestore != null && pendingPlaceStopRestore.first == placeUri) {
            stop = pendingPlaceStopRestore.second
            departureRun.onPlaceStopRestored()
        }
    }
    LaunchedEffect(shown?.place?.uri, stop) {
        val placeUri = shown?.place?.uri ?: return@LaunchedEffect
        departureRun?.onPlaceSheetStopChanged?.invoke(placeUri, stop)
    }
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
            val openSleptHere = writes?.composerSleptHere?.value == true
            writes?.clearComposerRequest(matchingComposer)
            if (openSleptHere) composer.openSleptHere() else composer.open()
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
                now = placePageNow(PlaceClock(now, zone, tzVersion), null),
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
    val activeDepartureRunUi = departureRun?.runUi
    if (activeDepartureRunUi != null && route == null) SystemBack { activeDepartureRunUi.onBack() }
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
    val actionPoint = placeActionPoint(shown.place, page.card)
    // Built once per place and point (it asks the core and the package manager), not per recomposition.
    val openInPlace = page.place.copy(point = actionPoint)
    val openInActions =
        remember(openIn, openInPlace.uri, openInPlace.point, openInPlace.name) { openIn?.actions?.invoke(openInPlace).orEmpty() }
    val zone = TimeZone.currentSystemDefault()
    // A night's stop is dated by the phone's day, as its posts' dates are shown: not by the place's.
    val phoneToday = now.toLocalDateTime(zone).date
    val context =
        PlacePageContext(
            // Opening hours are the place's own times: judged at its local time, not the phone's.
            now = placePageNow(PlaceClock(now, zone, tzVersion), shown.place, page.card),
            nowMillis = now.toEpochMilliseconds(),
            timeZone = zone,
            language = Locale.current.language,
            distance = distanceText(userLocation, actionPoint, currentDistanceUnit),
            provider = shown.provider,
            zonesVersion = tzVersion,
        )
    val pageDepartures = departures?.takeIf { page.departureStop?.let(it.stop::samePlace) == true }
    val canWrite = shown.place.hasPubkyUri
    if (writes != null && own != null && canWrite) RememberOwnPlace(page, pageDepartures, own, writes)
    val typedUi =
        rememberTypedPlace(
            places.typed?.takeIf { typedPosts && canWrite },
            page,
            pageDepartures,
            writes,
            own,
            context.nowMillis,
            typedPostsGrant,
            hazardSpeedCameras = hazardSpeedCameras,
            hazardPolice = hazardPolice,
        )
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
                    placeWriteActions(
                        page = page,
                        departures = pageDepartures,
                        own = own,
                        writes = writes,
                        onWrite = onWrite,
                        typedPosts = typedPosts,
                        onOpenComposer = { composer.open() },
                        onOpenSleptHere = { composer.openSleptHere() },
                    )
                } else {
                    null
                },
            onDirections =
                startDirections?.let { start -> directionsAction(start, shown.place, actionPoint) },
            onAddStop =
                if (route == null) {
                    actionPoint?.let { pt ->
                        onAddToRoute?.let { add -> { add(shown.place, page.title, pt) } }
                    }
                } else {
                    null
                },
            onAddThroughPoint =
                if (route == null) {
                    actionPoint?.let { pt ->
                        onAddThroughToRoute?.let { addThrough -> { addThrough(pt) } }
                    }
                } else {
                    null
                },
            directions = route,
            onReportProblem = page.noteTarget?.let { target -> onReportProblem?.let { open -> { open(target) } } },
            onEditPlace = page.osmEditTarget?.let { target -> onEditOsmPlace?.let { open -> { open(target) } } },
            onAddPlace = page.addOsmPlacePoint?.let { pt -> onAddOsmPlace?.let { open -> { open(pt) } } },
            onNotHere = onNotHere,
            routeStart = routeStartChoice(places.directions.takeIf { startDirections != null }, chosenStart, page),
            streetPhotos = streetPhotos?.takeIf { it.point == page.streetPhotoPoint }?.photos.orEmpty(),
            onOpenStreetPhoto = { photo -> onOpenStreetView(StreetViewStart.AtPhoto(photo, streetPhotos?.point)) },
            departures = pageDepartures,
            onSelectDeparture = departureRun?.onSelectDeparture,
            departureRowNotice = departureRun?.rowNotice,
            departureRun = activeDepartureRunUi.takeIf { route == null },
            initialPlaceScroll = departureRun?.initialPlaceScroll ?: 0,
            onPlaceScrollChanged =
                departureRun?.onPlaceScrollChanged?.let { report ->
                    { offset -> report(page.place.uri, offset) }
                },
            onPlaceScrollRestored = departureRun?.onPlaceScrollRestored,
            typed = typedUi,
            onWebsitePreviewVisible = places.pages::loadWebsitePreview,
            offlineMode = offlineMode,
            lookUpSites = openIn?.lookUpSites ?: LookUpSite.entries.toSet(),
            nexusServers = nexusServers,
        )
    val activeDraft = composer.activeDraft()
    val effectiveStop =
        when {
            route != null -> routeStop
            activeDepartureRunUi != null -> departureRun.runSheetStop ?: SheetStop.Half
            else -> stop
        }
    return placePageSlot(
        page,
        context,
        actions,
        effectiveStop,
        onStopChange = {
            when {
                route != null -> routeStop = it
                activeDepartureRunUi != null -> departureRun.onRunSheetStopChange(it)
                else -> stop = it
            }
            onSheetMoved()
        },
        onClosed = shown.onClose,
        onSheetShown = { sheetShown = it },
        onDragStart = onSheetMoved,
        inlineTagTrigger = inlineTagTrigger,
        bar = route?.let { ui -> { modifier -> RoutePanel(ui, page.title, modifier) } },
        composerOpen = canWrite && composer.open && route == null,
        shows = placeShows(page.place.uri, route, activeDepartureRunUi),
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
                                target = page.writeTarget(pageDepartures),
                                targetUri = page.place.uri,
                                typedPosts = typedPosts,
                                grant = typedPostsGrant,
                                visible = visible,
                                today = phoneToday,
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
                        today = phoneToday,
                        onNightChoiceChange = composer::updateNightChoice,
                        onEarlierDateChange = composer::updateEarlierDate,
                        onQuietToggle = composer::toggleQuiet,
                        onLevelToggle = composer::toggleLevel,
                        onLegalSignsToggle = composer::toggleLegalSigns,
                        onSpotChange =
                            if (page.place.source == PlaceSource.Coordinates && page.place.point != null) composer::updateSpot else null,
                        roundedPoint = page.place.point?.let(::roundedSpot),
                        geoPoint = page.place.uri.startsWith("geo:", ignoreCase = true),
                    )
                }
            },
    )
}

/**
 * What a place's slot shows ([PlacePageSlot.shows]): the place, and whether its directions, a
 * departure's run, a transit trip's page or its run are open over it.
 */
internal data class PlaceShows(
    val uri: String,
    val directions: Boolean,
    val run: DepartureTapKey?,
    val tripPage: Boolean,
    val tripRun: Boolean,
)

/**
 * Computes [PlaceShows] for [rememberPlacePage]: captures [uri], whether [route] directions are
 * open, the open [runUi]'s [DepartureTapKey] (while [route] is closed), and whether a transit
 * trip page or full trip run is open in [route].
 */
internal fun placeShows(
    uri: String,
    route: DirectionsUi?,
    runUi: DepartureRunUi?,
): PlaceShows {
    val transitFound = route?.directions?.status as? RouteStatus.TransitFound
    return PlaceShows(
        uri = uri,
        directions = route != null,
        run = runUi?.run?.key?.takeIf { route == null },
        tripPage = transitFound?.tripPageOpen == true,
        tripRun = transitFound?.tripRun != null,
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
    shows: Any? = null,
): PlacePageSlot =
    PlacePageSlot(
        shows = shows,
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
 * A place the user saved, tagged or listed keeps the name, point and summary its page shows, when the
 * phone has none for it ([WriteController.remember] decides; the first one kept stays, a summary taken
 * without Pinakes only until a full one comes); asked again when the page or the user's entries for it
 * change, so a page with no name or summary before its card loads keeps the card's.
 */
@Composable
private fun RememberOwnPlace(
    page: PlacePageState,
    departures: DeparturesState?,
    own: OwnData,
    writes: WriteController,
) {
    val target = page.writeTarget(departures)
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
    departures: DeparturesState?,
    writes: WriteController?,
    own: OwnData?,
    nowMillis: Long,
    grant: TypedPostsGrant,
    hazardSpeedCameras: Boolean = false,
    hazardPolice: Boolean = false,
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
    val viewer = own?.viewer
    val target = page.writeTarget(departures)
    val links = remember(linkList) { linkList.toSet() }
    val ownHere = own?.forPlace(links)?.typedPosts.orEmpty()
    val deleted = own?.deletedTypedPosts.orEmpty()
    val conditionUris =
        remember(index?.posts, ownHere, links, deleted) {
            (
                index
                    ?.posts
                    .orEmpty()
                    .filter { it.content is to.pubky.maps.typed.TypedContent.Condition && normalize(it.parent) in links }
                    .map { it.uri } +
                    ownHere
                        .filter { it.draft is to.pubky.maps.write.TypedDraft.Condition }
                        .mapNotNull { it.uri }
            ).filterNot { it in deleted }.toSet()
        }
    // Closed with the page or the switch; asked again only when the links, viewer, or condition URIs change.
    DisposableEffect(typed) { onDispose { typed?.place?.close() } }
    LaunchedEffect(typed, asked, conditionUris, viewer) {
        typed?.index?.refresh()
        typed?.place?.open(
            asked,
            known = index?.posts.orEmpty().mapTo(HashSet()) { it.uri },
            confirmUris = conditionUris,
            viewer = viewer,
        )
    }
    if (typed == null) return null
    val ownPostTags =
        when {
            own == null || viewer == null -> null
            own.known || own.postTags.isNotEmpty() -> own.postTags
            else -> null
        }
    val ownKnown = own?.known == true
    val removedPostTags = own?.removedPostTags.orEmpty()
    val follows = index?.follows.orEmpty()
    return remember(
        links,
        index?.posts,
        follows,
        ownHere,
        ownPostTags,
        ownKnown,
        removedPostTags,
        deleted,
        nexus,
        viewer,
        nowMillis,
        target,
        grant,
        writes,
        hazardSpeedCameras,
        hazardPolice,
    ) {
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
            follows = follows,
            ownPostTags = ownPostTags,
            ownKnown = ownKnown,
            removedPostTags = removedPostTags,
            onConfirmCondition =
                if (writes != null) {
                    { postUri, label, currentMine ->
                        if (writes.needsSignIn(WriteIntent.ConfirmCondition)) {
                            writes.signInFirst(
                                target,
                                WriteIntent.ConfirmCondition,
                                confirmPostUri = postUri,
                                confirmLabel = label,
                            )
                        } else {
                            writes.toggleConditionConfirmation(target, postUri, label, fallbackMine = currentMine)
                        }
                    }
                } else {
                    null
                },
            allowSpeedCameraHazards = hazardSpeedCameras,
            allowPoliceHazards = hazardPolice,
            onDelete = { uri -> writes?.deleteTypedPost(target, uri) },
        )
    }
}

/** How many of a place's links the Experimental Nexus is asked about. */
private const val MAX_TYPED_LINKS = 3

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
internal suspend fun MapState.moveToStep(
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
    return !hasRegions && rest.zoom reaches RegionNotice.MIN_ZOOM && rest.view != null && areas.any { it.overlaps(rest.view) }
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
 * The region notice for the map resting at [rest]: [regionNotice] at its centre, in Offline mode or
 * without a connection. Only an area that holds the centre silences it; [rest]'s visible bounds are
 * not read, unlike [customAreaInView]: an area that only reaches into the view at an edge keeps its
 * map drawn, while the notice still says what the phone holds at the centre—"No map of this area",
 * or the download chip and download state of the region there.
 */
internal fun mapRegionNotice(
    offlineMode: Boolean,
    connected: Boolean,
    rest: MapRestView?,
    tree: RegionTree?,
    boundaries: RegionBoundaries?,
    phone: RegionsState,
    dismissed: Set<String>,
    ready: String?,
    areas: List<AreaBounds>,
): RegionNotice? =
    rest?.let { (lon, lat, zoom) ->
        regionNotice(offlineMode || !connected, zoom, lon, lat, tree, boundaries, phone, dismissed, ready, areas)
    }

/**
 * Offline mode and the downloaded regions on the map: the notice of the region around the map's
 * resting centre (from zoom 7, in Offline mode or without a connection), what a tap on it does
 * (Download, with the mobile-data question; else Offline maps), its dismissal for this run, and
 * "is ready" for 2 s after its download ends.
 */
@Composable
internal fun mapRegionsUi(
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
    val notice = mapRegionNotice(offlineMode, connected, rest, catalog.tree, boundaries, phone, dismissed, ready, areas)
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
        collectRestingViews(
            isCameraMoving = { mapState.isCameraMoving },
            currentView = { mapState.viewport },
            // Typed coordinates and a dropped pin never leave the phone (layerMayAsk), not even as a cell.
            layerHeld = { layerHeld.value },
        ) { viewport ->
            val bounds = viewport.visibleBounds
            // A view across the antimeridian is left out (no box can say it to Overpass).
            val view = viewBox(bounds.west, bounds.south, bounds.east, bounds.north) ?: return@collectRestingViews
            onIdle(view, viewport.cameraPosition.zoom, servers, online)
        }
    }
}

/**
 * Emits resting [currentView] values after [restDelayMs] (skipping the delay on initial stationary
 * composition), while skipping emission if [layerHeld] is true without restarting or re-emitting when
 * [layerHeld] later clears.
 */
suspend fun <V : Any> collectRestingViews(
    isCameraMoving: () -> Boolean,
    currentView: () -> V?,
    layerHeld: () -> Boolean,
    restDelayMs: Long = CAMERA_REST_MS,
    onRest: (V) -> Unit,
) {
    var instant = !isCameraMoving()
    snapshotFlow { if (isCameraMoving()) null else currentView() }
        .filterNotNull()
        .collectLatest { view ->
            if (layerHeld()) {
                instant = false
                return@collectLatest
            }
            if (instant) {
                instant = false
            } else {
                delay(restDelayMs)
            }
            if (layerHeld()) return@collectLatest
            onRest(view)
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
        collectRestingViews(
            isCameraMoving = { mapState.isCameraMoving },
            currentView = { mapState.viewport },
            layerHeld = { layerHeld.value },
        ) { viewport ->
            val bounds = viewport.visibleBounds
            val view = viewBox(bounds.west, bounds.south, bounds.east, bounds.north) ?: return@collectRestingViews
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
internal class SatelliteImageryState(
    val credits: List<AttributionLink>,
    val noSharperImagery: Boolean,
)

/** Dead-reckoned guidance position and heading drawn instead of the live GPS dot when estimated. */
@Immutable
data class EstimatedLocation(
    val point: GeoPoint,
    val bearingDegrees: Double,
)

internal fun estimatedLocationOf(directions: Directions?): EstimatedLocation? {
    if (directions == null || !directions.guiding || !directions.positionEstimated) return null
    val pos = directions.position ?: return null
    return EstimatedLocation(pos, directions.progress?.ahead ?: 0.0)
}

@Composable
internal fun UserLocationIndicator(
    locationState: LocationState,
    estimated: EstimatedLocation? = null,
) {
    if (estimated != null) {
        LocationIndicatorLayer(
            id = USER_LOCATION_LAYER_ID,
            location = Position(longitude = estimated.point.lon, latitude = estimated.point.lat),
            bearing = Bearing.North + estimated.bearingDegrees.degrees,
            accuracyRadius = 0.meters,
            bearingAccuracy = null,
            bearingAccuracyColor = const(Color.Transparent),
            accuracyRadiusColor = Color.Transparent,
            accuracyRadiusBorderColor = Color.Transparent,
            topImage =
                LocationIndicatorDefaults.topImage(
                    color = MapColors.LocationDotEstimatedCenter,
                    borderColor = MapColors.LocationDotEstimated,
                ),
            bearingImage = LocationIndicatorDefaults.bearingImage(color = MapColors.LocationBearingEstimated),
        )
    } else {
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
}

@Composable
internal fun rememberSatelliteImageryState(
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
internal class ForagingMapState(
    val on: Boolean,
    val cellsState: State<List<ForagingForecast>?>,
    val forestsState: State<List<ForagingForest>?>,
    val findsState: State<List<ForagingFindArea>?>,
    val layerState: ForagingLayerState?,
    val forestLayerState: ForagingForestLayerState?,
    val findLayerState: ForagingFindsState?,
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
        layerState = foragingState,
        forestLayerState = foragingForestState,
        findLayerState = foragingFindState,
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
internal fun foragingIdleEffects(
    mapState: MapState,
    places: PlaceServices?,
    servers: ServerLists,
    foraging: ForagingMapState,
    online: Boolean,
    layerHeld: State<Boolean>,
    areaPickerOpen: Boolean,
    typedPosts: Boolean,
    writes: WriteController?,
    regionCellOverride: ForagingCell? = null,
): ForagingFindCell? {
    val foragingLayer = places?.foraging
    val foragingForestLayer = places?.foragingForests
    val foragingFindLayer = places?.foragingFinds
    val openMeteoServers = remember(servers) { servers[Service.OpenMeteo].map { it.url } }
    val overpassServers = remember(servers) { servers[Service.Overpass].map { it.url } }
    val photonServers = remember(servers) { servers[Service.Photon].map { it.url } }
    val activeRegionCell = foraging.activeCell ?: regionCellOverride
    LaunchedEffect(foragingLayer, activeRegionCell, photonServers, online) {
        val cell = activeRegionCell ?: return@LaunchedEffect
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

@Composable
private fun rememberEmissionZonesClock(active: Boolean): Instant? {
    if (!active) return null
    var resumeTick by remember { mutableStateOf(0) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        resumeTick++
    }
    val now by remember(resumeTick) { minuteClock() }.collectAsStateWithLifecycle(Clock.System.now())
    return now
}

@Stable
internal class MapDetailLayers(
    val typeTiles: State<Pair<MapType, ServerEntry>?>,
    val overlayTiles: State<List<Pair<MapDetail, ServerEntry>>>,
    val photoTiles: State<StreetPhotoTiles?>,
    val btcMapPlaces: State<List<BitcoinPlace>?>,
    val bitcoinOsmPlaces: State<List<BitcoinPlace>?>,
    val wheelchairPlaces: State<List<WheelchairPlace>?>,
    val veganPlaces: State<List<VeganPlace>?>,
    val motorhomePlaces: State<List<MotorhomePlace>?>,
    val trailWays: State<List<TrailWay>?>,
    val overpassServers: List<String>,
    val btcMapAttribution: List<AttributionLink>,
    val layersUi: MapLayersUi?,
    val tileStates: State<Map<Service, TileLayerState>>,
    val tileServers: Map<Service, List<ServerEntry>>,
    val photoLayerState: State<StreetPhotoLayerState?>,
    val bitcoinState: State<BitcoinLayerState?>,
    val wheelchairState: State<WheelchairLayerState?>,
    val veganState: State<VeganLayerState?>,
    val motorhomesState: State<MotorhomeLayerState?>,
    val trailConditionsState: State<TrailConditionsLayerState?>,
    val transitOverpassState: State<TransitOverpassLayerState?>,
    val transitOverpassCollections: State<TransitOverpassCollections?>,
    val customTransitServer: Boolean,
    val transitCatalogPending: Boolean,
    val transitVectorDrawn: State<Boolean>,
    val emissionZonesLoaded: Boolean = false,
    val emissionZones: List<EmissionZone> = emptyList(),
    val emissionZoneMapDataState: State<EmissionZoneMapData> = mutableStateOf(EmptyEmissionZoneMapData),
    val onRetryDetail: (MapDetail) -> Unit,
) {
    val satelliteActive: Boolean get() = typeTiles.value?.first == MapType.Satellite
    val creditOsm: Boolean
        get() =
            bitcoinOsmPlaces.value != null ||
                veganPlaces.value != null ||
                motorhomePlaces.value != null ||
                trailWays.value != null ||
                transitVectorDrawn.value ||
                transitOverpassCollections.value?.isEmpty == false ||
                emissionZones.isNotEmpty()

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
    persistedLayerChoice: MapLayerChoice,
    activeTheme: MapTheme?,
    onOpenTheme: (MapTheme) -> Unit,
    currentStyleUrl: String?,
    foraging: ForagingMapState,
    hasEmissionClass: Boolean,
    emissionZonesLoaded: Boolean,
    emissionZones: List<EmissionZone>,
    emissionZoneMapData: EmissionZoneMapData = EmptyEmissionZoneMapData,
    layers: MapLayerConfig,
    transitVectorActive: Boolean = false,
    customTransitServer: Boolean = false,
    transitCatalogPending: Boolean = false,
    transitVectorDrawn: Boolean = false,
    transitVectorRemoteFailed: Boolean = false,
    onRetryTransit: () -> Unit = {},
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

    val motorhomesLayer = places?.motorhomes
    val motorhomesState =
        motorhomesLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val motorhomesOn = MapDetail.Motorhomes in shownDetails
    LaunchedEffect(motorhomesLayer, motorhomesOn) { if (!motorhomesOn) motorhomesLayer?.hide() }
    val motorhomePlaces =
        rememberUpdatedState(
            motorhomesState?.takeIf { motorhomesOn && !it.zoomedOut }?.places?.takeIf { it.isNotEmpty() },
        )

    val trailConditionsLayer = places?.trailConditions
    val trailConditionsState =
        trailConditionsLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    val hikingOn = MapDetail.Hiking in shownDetails
    LaunchedEffect(trailConditionsLayer, hikingOn) { if (!hikingOn) trailConditionsLayer?.hide() }
    val trailWays =
        rememberUpdatedState(
            trailConditionsState?.takeIf { hikingOn && !it.zoomedOut }?.places?.takeIf { it.isNotEmpty() },
        )

    val transitOn = MapDetail.Transit in shownDetails
    val transitOverpassActive = !transitVectorActive && !customTransitServer && !transitCatalogPending
    val transitOverpassLayer = places?.transitOverpass
    val transitOverpassState =
        transitOverpassLayer
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
    LaunchedEffect(transitOverpassLayer, transitOn, transitOverpassActive) {
        if (!transitOn || !transitOverpassActive) transitOverpassLayer?.hide()
    }
    val rawTransitOverpassCells =
        transitOverpassState
            ?.takeIf { transitOn && transitOverpassActive && !it.zoomedOut }
            ?.places
            ?.takeIf { it.isNotEmpty() }
    val transitOverpassCollections =
        rememberTransitOverpassCollections(
            rawCells = rawTransitOverpassCells,
            active = transitOn && transitOverpassActive,
        )
    val transitOverpassDrawn = transitOverpassCollections.value?.isEmpty == false
    val transitOverpassUnreachable = transitOverpassActive && transitOn && transitOverpassState?.unreachable == true

    val tileLayers = places?.tileLayers
    val tileStates =
        tileLayers
            ?.state
            ?.collectAsStateWithLifecycle()
            ?.value
            .orEmpty()
    val tileServices =
        remember(layerChoice, transitVectorActive, customTransitServer) {
            layerChoice.tileServices(transitVectorActive, customTransitServer)
        }
    LaunchedEffect(tileLayers, tileServices, servers) {
        if (tileLayers == null) return@LaunchedEffect
        for (service in TILE_LAYER_SERVICES) {
            if (service in tileServices) tileLayers.show(service, servers[service]) else tileLayers.hide(service)
        }
    }

    fun shownServer(service: Service?): ServerEntry? = service?.let { (tileStates[it] as? TileLayerState.Shown)?.server }
    val typeTiles = rememberUpdatedState(shownServer(layerChoice.shownType.service)?.let { layerChoice.shownType to it })
    val transitTilesActive = customTransitServer && !transitVectorActive
    val overlayTiles =
        rememberUpdatedState(
            shownDetails
                .filter { it.service in TILE_LAYER_SERVICES && (transitTilesActive || it != MapDetail.Transit) }
                .mapNotNull { detail ->
                    shownServer(detail.service)?.let { detail to it }
                },
        )
    // Only where both runners are, so every toggle of the panel draws what it says.
    val layersUi =
        if (photoLayer != null && tileLayers != null) {
            val activeNotDrawn =
                layerChoice.withNotDrawn(
                    tileStates = tileStates,
                    streetPhotosDrawn = photoTiles.value != null,
                    bitcoinDrawn = bitcoinDrawn,
                    wheelchairUnreachable = wheelchairOn && wheelchairState?.unreachable == true,
                    veganUnreachable = veganOn && veganState?.unreachable == true,
                    motorhomesUnreachable = motorhomesOn && motorhomesState?.unreachable == true,
                    hikingTrailsDrawn = trailWays.value != null,
                    foragingUnreachable =
                        foraging.on && foraging.cellsState.value == null && foraging.unreachable,
                    transitVectorActive = transitVectorActive,
                    transitVectorDrawn = transitVectorDrawn,
                    customTransitServer = customTransitServer,
                    transitOverpassDrawn = transitOverpassDrawn,
                )
            MapLayersUi(
                // The button counts a layer only once its tiles or data are on the map.
                choice =
                    persistedLayerChoice.copy(
                        notDrawnTypes = activeNotDrawn.notDrawnTypes,
                        notDrawnDetails = activeNotDrawn.notDrawnDetails,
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
                        motorhomesUnreachable = motorhomesOn && motorhomesState?.unreachable == true,
                        trailConditionsUnreachable = hikingOn && trailConditionsState?.unreachable == true,
                        foragingUnreachable =
                            (MapDetail.Foraging in persistedLayerChoice.details) && foraging.anyLayerUnreachable,
                        transitVectorUnreachable = transitVectorRemoteFailed,
                        transitVectorActive = transitVectorActive,
                        customTransitServer = customTransitServer,
                        transitOverpassUnreachable = transitOverpassUnreachable,
                    ),
                onRetry = {
                    if (MapDetail.PubkyPlaces in shownDetails && places.layer.state.value.unreachable) {
                        places.layer.retry()
                    }
                    if (photoLayerState == StreetPhotoLayerState.Unreachable) photoLayer.show(panoramaxServers)
                    if (bitcoinUnreachable) bitcoinLayer.show(btcMapServers, online = layerChoice.usable)
                    wheelchairLayer?.tryAgain()
                    veganLayer?.tryAgain()
                    motorhomesLayer?.tryAgain()
                    trailConditionsLayer?.tryAgain()
                    foraging.retryAll()
                    if (transitVectorActive && MapDetail.Transit in shownDetails) onRetryTransit()
                    if (transitOverpassActive && MapDetail.Transit in shownDetails) transitOverpassLayer?.tryAgain()
                    for (service in tileServices) tileLayers.retry(service, servers[service])
                },
                bitcoinNeedsList =
                    bitcoinNeedsList(
                        persistedLayerChoice,
                        needsConnection =
                            bitcoinState == BitcoinLayerState.NeedsConnection,
                    ),
                hasEmissionClass = hasEmissionClass,
                activeTheme = activeTheme,
                onOpenTheme = onOpenTheme,
            )
        } else {
            null
        }
    val btcMapAttribution = remember(servers) { servers[Service.BtcMap].flatMap { it.attribution } }
    val tileServers = remember(servers) { TILE_LAYER_SERVICES.associateWith { servers[it] } }
    val tileStatesState = rememberUpdatedState(tileStates)
    val photoLayerStateHolder = rememberUpdatedState(photoLayerState)
    val bitcoinStateHolder = rememberUpdatedState(bitcoinState)
    val wheelchairStateHolder = rememberUpdatedState(wheelchairState)
    val veganStateHolder = rememberUpdatedState(veganState)
    val motorhomesStateHolder = rememberUpdatedState(motorhomesState)
    val trailConditionsStateHolder = rememberUpdatedState(trailConditionsState)
    val transitOverpassStateHolder = rememberUpdatedState(transitOverpassState)
    val transitVectorDrawnHolder = rememberUpdatedState(transitVectorActive && transitOn && transitVectorDrawn)
    val emissionZoneMapDataHolder = rememberUpdatedState(emissionZoneMapData)
    return MapDetailLayers(
        typeTiles = typeTiles,
        overlayTiles = overlayTiles,
        photoTiles = photoTiles,
        btcMapPlaces = btcMapPlaces,
        bitcoinOsmPlaces = bitcoinOsmPlaces,
        wheelchairPlaces = wheelchairPlaces,
        veganPlaces = veganPlaces,
        motorhomePlaces = motorhomePlaces,
        trailWays = trailWays,
        overpassServers = overpassServers,
        btcMapAttribution = btcMapAttribution,
        layersUi = layersUi,
        tileStates = tileStatesState,
        tileServers = tileServers,
        photoLayerState = photoLayerStateHolder,
        bitcoinState = bitcoinStateHolder,
        wheelchairState = wheelchairStateHolder,
        veganState = veganStateHolder,
        motorhomesState = motorhomesStateHolder,
        trailConditionsState = trailConditionsStateHolder,
        transitOverpassState = transitOverpassStateHolder,
        transitOverpassCollections = transitOverpassCollections,
        customTransitServer = customTransitServer,
        transitCatalogPending = transitCatalogPending,
        transitVectorDrawn = transitVectorDrawnHolder,
        emissionZonesLoaded = emissionZonesLoaded,
        emissionZones = emissionZones,
        emissionZoneMapDataState = emissionZoneMapDataHolder,
        onRetryDetail = { detail ->
            when (detail) {
                MapDetail.PubkyPlaces -> {
                    places?.layer?.retry()
                }

                MapDetail.StreetPhotos -> {
                    photoLayer?.show(panoramaxServers)
                }

                MapDetail.Transit -> {
                    when {
                        customTransitServer -> detail.service?.let { service -> tileLayers?.retry(service, servers[service]) }
                        transitVectorActive -> onRetryTransit()
                        else -> transitOverpassLayer?.tryAgain()
                    }
                }

                MapDetail.Cycling -> {
                    detail.service?.let { service -> tileLayers?.retry(service, servers[service]) }
                }

                MapDetail.Hiking -> {
                    tileLayers?.retry(Service.Hiking, servers[Service.Hiking])
                    trailConditionsLayer?.tryAgain()
                }

                MapDetail.Bitcoin -> {
                    bitcoinLayer?.show(btcMapServers, online = layerChoice.usable)
                }

                MapDetail.Wheelchair -> {
                    wheelchairLayer?.tryAgain()
                }

                MapDetail.Vegan -> {
                    veganLayer?.tryAgain()
                }

                MapDetail.Motorhomes -> {
                    motorhomesLayer?.tryAgain()
                }

                MapDetail.Foraging -> {
                    foraging.retryAll()
                }

                MapDetail.Bookmarks, MapDetail.Outdoor, MapDetail.EmissionZones -> {}
            }
        },
    )
}

@Composable
private fun DetailLayersIdleEffects(
    mapState: MapState,
    places: PlaceServices?,
    shownDetails: List<MapDetail>,
    transitOverpassActive: Boolean,
    overpassServers: List<String>,
    online: Boolean,
    layerHeld: State<Boolean>,
) {
    // Kept regions and custom areas add OpenStreetMap bitcoin places that BTC Map lacks when resting from zoom 14.
    val bitcoinLayer = places?.bitcoin
    if (bitcoinLayer != null && MapDetail.Bitcoin in shownDetails) {
        LaunchedEffect(mapState, bitcoinLayer) {
            collectRestingViews(
                isCameraMoving = { mapState.isCameraMoving },
                currentView = { mapState.viewport },
                layerHeld = { false },
            ) { viewport ->
                val bounds = viewport.visibleBounds
                val view = viewBox(bounds.west, bounds.south, bounds.east, bounds.north) ?: return@collectRestingViews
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
    val motorhomesLayer = places?.motorhomes
    if (motorhomesLayer != null && MapDetail.Motorhomes in shownDetails) {
        OverpassLayerIdle(mapState, overpassServers, online, layerHeld, motorhomesLayer, motorhomesLayer::onCameraIdle)
    }
    val trailConditionsLayer = places?.trailConditions
    if (trailConditionsLayer != null && MapDetail.Hiking in shownDetails) {
        OverpassLayerIdle(
            mapState,
            overpassServers,
            online,
            layerHeld,
            trailConditionsLayer,
            trailConditionsLayer::onCameraIdle,
        )
    }
    val transitOverpassLayer = places?.transitOverpass
    if (transitOverpassLayer != null && transitOverpassActive && MapDetail.Transit in shownDetails) {
        OverpassLayerIdle(
            mapState,
            overpassServers,
            online,
            layerHeld,
            transitOverpassLayer,
            transitOverpassLayer::onCameraIdle,
        )
    }
}

@Stable
internal class MapDirectionsState(
    val startDirections: StartDirections?,
    val directionsUi: DirectionsUi?,
    val startTrackGuidance: ((OpenTrack, TravelMode) -> Unit)? = null,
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
    guidancePlaceName: String,
    guidanceBackground: GuidanceBackground?,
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
        val found = open.routeToFit ?: return@LaunchedEffect
        val route = found.route
        val room = routeRoom(pageRoomsOf(open.placeUri))
        // A step tapped during the wait is what the map shows (DirectionsController.showStep).
        if (dir.directions.value
                ?.routeToFit
                ?.route != route
        ) {
            return@LaunchedEffect
        }
        dir.routeFitted(route)
        routeBounds(found.routes.flatMap { it.points })?.let { bounds ->
            moves.toFit(
                bounds,
                CameraFit(fitPadding = routeFitPadding(room, mapState.viewport?.size)),
            )
        }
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
    val startTrackGuidance = directions?.let { rememberStartTrackGuidance(it, locationState, guidanceBackground) }
    val settingsLauncher = rememberSystemSettingsLauncher()
    // Back from the phone's location setting (Turn on location, or the user's own way there): the
    // position is asked for again, as Try again would, instead of the card still saying location is off.
    val directionsNow by rememberUpdatedState(directionsState)
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) {
        val waiting = directionsNow
        if (waiting != null && asksAgainOnReturn(waiting.status)) {
            if (waiting.isSavedRoute) {
                startTrackGuidance?.retryLocation()
            } else {
                startDirections?.again(waiting)
            }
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
    val (routeArrival, legArrivals) = rememberPlannedArrivals(directionsState, foundRoute, clockInstant)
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
                    removeStopWithUndo(directions, directionsState, index, snackbarHostState, scope)
                },
                onMoveStop = directions::moveStop,
                onOptimizeStops =
                    if (directionsState.canOptimizeStops) {
                        { optimizeStopsWithUndo(directions, directionsState, snackbarHostState, scope) }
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
                    val startNow = {
                        val fix = locationState.lastLocation
                        val age = locationState.lastLocationMeasurementMark?.elapsedNow()?.coerceAtLeast(Duration.ZERO) ?: Duration.ZERO
                        directions.startGuidance(
                            fix?.position?.let { GeoPoint(it.latitude, it.longitude) },
                            fix?.horizontalAccuracy?.inMeters,
                            fix?.measuredAt,
                            placeName = guidancePlaceName,
                            age = age,
                        )
                    }
                    if (guidanceBackground != null) {
                        guidanceBackground.prepareStart(startNow)
                    } else {
                        startNow()
                    }
                },
                onUseDirectRoute = directions::useDirectRoute.takeIf { directionsState.emissionBypass?.taken == true },
                onUseEmissionBypass = directions::useEmissionBypass.takeIf { directionsState.emissionBypass?.taken == false },
                onParkAndRide =
                    if (startController != null && directionsState.hasBlockedDestinationZone() && foundRoute != null) {
                        {
                            val blockedZones = blockedDestinationZones(directionsState)
                            val area = parkAndRideSearchArea(directionsState, foundRoute.route, blockedZones)
                            startController.close()
                            startController.searchOutsideZones("Park and ride", area) { pt ->
                                isPointInsideZones(pt, blockedZones)
                            }
                            onChooseEnd(if (directionsState.reversed) RouteEndChoice.Other else RouteEndChoice.Place)
                        }
                    } else {
                        null
                    },
            )
        } else {
            null
        }
    return MapDirectionsState(startDirections, directionsUi, startTrackGuidance?.start)
}

@Composable
internal fun rememberOpenTrackUi(
    track: OpenTrack?,
    onCloseTrack: () -> Unit,
    onShareTrack: ((trimEnds: Boolean) -> Unit)?,
    trackSaved: Boolean,
    onSaveTrack: (() -> Unit)?,
    onStartTrack: ((OpenTrack, TravelMode) -> Unit)? = null,
    onSelectTrackMode: ((TravelMode) -> Unit)? = null,
    onReverseTrack: (() -> Unit)? = null,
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
    // A mark the profile moves out of the map left in view pans the map to it, as OsmAnd's track chart does.
    val openTrack by rememberUpdatedState(track)
    val currentTrackMark by rememberUpdatedState(trackMark)
    LaunchedEffect(mapState) {
        keepTrackMarkInView(snapshotFlow { trackMarkPoint(openTrack, currentTrackMark) }, mapState.keepInViewMap(moves), cardCover)
    }
    return rememberOpenTrackSlot(
        track = track,
        onCloseTrack = onCloseTrack,
        onShareTrack = onShareTrack,
        trackSaved = trackSaved,
        onSaveTrack = onSaveTrack,
        onStartTrack = onStartTrack,
        onSelectTrackMode = onSelectTrackMode,
        onReverseTrack = onReverseTrack,
        placeOpen = placeOpen,
        searchOpen = searchOpen,
        mapTaken = mapTaken,
        hasPlacePage = hasPlacePage,
        trackMark = trackMark,
        onTrackMarkChange = onTrackMarkChange,
        onCardPlacedFor = onCardPlacedFor,
        startDirections = startDirections,
        openTapped = openTapped,
    )
}

/**
 * The open track's sheet/panel slot and Back/mark effects without MapLibre dependencies, so
 * Robolectric tests can verify card visibility, Back closing, mark clearing and Directions to start.
 */
@Composable
fun rememberOpenTrackSlot(
    track: OpenTrack?,
    onCloseTrack: () -> Unit,
    onShareTrack: ((trimEnds: Boolean) -> Unit)?,
    trackSaved: Boolean,
    onSaveTrack: (() -> Unit)?,
    placeOpen: Boolean,
    searchOpen: Boolean,
    mapTaken: Boolean,
    hasPlacePage: Boolean,
    trackMark: TrackMarkAt?,
    onTrackMarkChange: (TrackMarkAt?) -> Unit,
    onCardPlacedFor: (Long) -> Unit,
    startDirections: StartDirections?,
    openTapped: (PlaceRef) -> Unit,
    onStartTrack: ((OpenTrack, TravelMode) -> Unit)? = null,
    onSelectTrackMode: ((TravelMode) -> Unit)? = null,
    onReverseTrack: (() -> Unit)? = null,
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
    var trackStop by rememberSaveable(trackCard?.openedAt) {
        mutableStateOf(trackCard?.let { initialTrackSheetStop(it.track) } ?: SheetStop.Lowest)
    }
    var trackSheetShown by remember { mutableStateOf(false) }
    SystemBack(enabled = trackCard != null) { if (trackSheetShown) trackStop = SheetStop.Hidden else onCloseTrack() }
    // A place, a search or directions over the track take its mark away with its card.
    val trackCardShown = trackCard != null
    LaunchedEffect(trackCardShown) { onTrackMarkChange(keptTrackMark(trackMark, trackCardShown)) }
    return trackCard?.takeIf { !hasPlacePage }?.let { open ->
        val toStart = trackStartDirections(open, startDirections, openTapped)
        val onStart = onStartTrack?.let { start -> { mode: TravelMode -> start(open, mode) } }
        val mark = trackMark?.takeIf { it.openedAt == open.openedAt }?.fraction
        val onMark = { at: Double -> onTrackMarkChange(TrackMarkAt(open.openedAt, at)) }
        PlacePageSlot(
            shows = open.openedAt,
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
                        onStart = onStart,
                        onSelectMode = onSelectTrackMode,
                        onReverse = onReverseTrack,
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
                    onStart = onStart,
                    onSelectMode = onSelectTrackMode,
                    onReverse = onReverseTrack,
                    onDirectionsToStart = toStart,
                    profileMark = mark,
                    onProfileMark = onMark,
                )
            },
        )
    }
}

/** Opens tracks without an elevation profile at [SheetStop.Half] so **Start** shows right away. */
internal fun initialTrackSheetStop(track: Track): SheetStop = if (shownProfile(track) == null) SheetStop.Half else SheetStop.Lowest

internal fun mapControlsUi(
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
internal fun GeoPoint.pinKey(): String = "$lat,$lon"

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

internal fun formatCoordLabel(point: GeoPoint): String = "${formatCoordinate(point.lat)}, ${formatCoordinate(point.lon)}"

internal fun LinkTravelMode.toRoutingMode(): TravelMode =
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

private fun settledStopUndoBaselineOrNull(
    prev: Directions?,
    latest: Directions?,
): Directions? {
    if (prev == null || latest == null) return null
    if (latest.opening != prev.opening || latest.from != prev.from) return null
    if (latest.throughPoints == prev.throughPoints) return latest
    val samePendingRequestSettled =
        latest.request == prev.request &&
            prev.status is RouteStatus.Finding &&
            latest.status !is RouteStatus.Finding
    return if (samePendingRequestSettled) latest else null
}

private suspend fun showRouteUndoSnackbar(
    snackbarHostState: SnackbarHostState,
    directions: DirectionsController,
    message: String,
    baselineAtAction: Directions?,
): SnackbarResult =
    coroutineScope {
        snackbarHostState.currentSnackbarData?.dismiss()
        var baseline =
            settledStopUndoBaselineOrNull(baselineAtAction, directions.directions.value)
                ?: return@coroutineScope SnackbarResult.Dismissed
        var dismissedByChange = false
        val showDeferred =
            async(start = CoroutineStart.UNDISPATCHED) {
                snackbarHostState.showSnackbar(
                    message = message,
                    actionLabel = "Undo",
                    duration = SnackbarDuration.Short,
                )
            }
        val watch =
            launch(start = CoroutineStart.UNDISPATCHED) {
                directions.directions.collect { latest ->
                    val next = settledStopUndoBaselineOrNull(baseline, latest)
                    if (next != null) {
                        baseline = next
                    } else {
                        dismissedByChange = true
                        snackbarHostState.currentSnackbarData?.dismiss()
                        showDeferred.cancel()
                        cancel()
                    }
                }
            }
        try {
            showDeferred.await()
        } catch (e: CancellationException) {
            if (dismissedByChange) SnackbarResult.Dismissed else throw e
        } finally {
            watch.cancel()
        }
    }

/** Removes the stop at [index] and offers Undo in [snackbarHostState] until the points or start change. */
fun removeStopWithUndo(
    directions: DirectionsController,
    directionsState: Directions,
    index: Int,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
) {
    val stop = directionsState.stops.getOrNull(index)
    val opening = directionsState.opening
    val wasReversed = directionsState.reversed
    val remainingStops = directionsState.stops.filterIndexed { i, _ -> i != index }
    val throughBefore = directionsState.throughPoints
    directions.removeStop(index)
    val baseline = directions.directions.value
    if (stop != null) {
        scope.launch {
            val result = showRouteUndoSnackbar(snackbarHostState, directions, "Removed ${stop.name}", baseline)
            val now = directions.directions.value
            if (result == SnackbarResult.ActionPerformed && now?.opening == opening) {
                when {
                    now.reversed == wasReversed && now.stops == remainingStops -> {
                        directions.restoreStop(index, stop, throughBefore)
                    }

                    now.reversed != wasReversed && now.stops == remainingStops.reversed() -> {
                        val restoreAt = now.stops.size - index
                        directions.restoreStop(
                            restoreAt,
                            stop,
                            reversedThroughPoints(throughBefore, remainingStops.size + 1),
                        )
                    }
                }
            }
        }
    }
}

/** Reorders stops via `/optimized_route` and offers Undo in [snackbarHostState] until the points or start change. */
fun optimizeStopsWithUndo(
    directions: DirectionsController,
    directionsState: Directions,
    snackbarHostState: SnackbarHostState,
    scope: CoroutineScope,
) {
    val opening = directionsState.opening
    val wasReversed = directionsState.reversed
    val throughBefore = directionsState.throughPoints
    directions.optimizeStops { previousStops, changed ->
        val currentNow = directions.directions.value
        if (currentNow?.opening != opening) return@optimizeStops
        val optimizedStops = currentNow.stops
        scope.launch {
            if (changed) {
                val result = showRouteUndoSnackbar(snackbarHostState, directions, "Stops reordered", currentNow)
                val after = directions.directions.value
                if (result == SnackbarResult.ActionPerformed && after?.opening == opening) {
                    when {
                        after.reversed == wasReversed && after.stops == optimizedStops -> {
                            directions.setStops(previousStops, throughBefore)
                        }

                        after.reversed != wasReversed && after.stops == optimizedStops.reversed() -> {
                            directions.setStops(
                                previousStops.reversed(),
                                reversedThroughPoints(throughBefore, previousStops.size),
                            )
                        }
                    }
                }
            } else {
                snackbarHostState.currentSnackbarData?.dismiss()
                snackbarHostState.showSnackbar(
                    message = "Already in best order",
                    duration = SnackbarDuration.Short,
                )
            }
        }
    }
}
