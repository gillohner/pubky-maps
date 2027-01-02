package to.pubky.maps.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.SharedTransitionLayout
import androidx.compose.animation.SharedTransitionScope
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.paneTitle
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpOffset
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import to.pubky.maps.account.AccountUser
import to.pubky.maps.account.ProfileAvatar
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.routing.EmissionZoneDetailDialog
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.LocalRouteOptions
import to.pubky.maps.routing.MapEmissionZoneDetail
import to.pubky.maps.routing.RouteEmissionZoneWarning
import to.pubky.maps.search.OvernightBottomCardPager
import to.pubky.maps.search.OvernightFilterIconRow
import to.pubky.maps.search.OvernightSpotExtras
import to.pubky.maps.search.PlaceKind
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SEARCH_HINT
import to.pubky.maps.search.SEARCH_OFFLINE_HINT
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchBar
import to.pubky.maps.search.SearchBarHeight
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchReach
import to.pubky.maps.search.SearchScope
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SourceState
import to.pubky.maps.search.categoryOnMap
import to.pubky.maps.search.pinIcon
import to.pubky.maps.search.recentsFor
import to.pubky.maps.search.showsSkeleton
import to.pubky.maps.search.statusLine
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.LocalTransitionScopes
import to.pubky.maps.ui.MapColors
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.RideFade
import to.pubky.maps.ui.SEARCH_BAR_BOUNDS
import to.pubky.maps.ui.SheetFrame
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SidePanelMinWidth
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.TransitionScopes
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.rememberAssistiveService
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.ui.sharedBoundsOf
import to.pubky.maps.ui.sidePanelWidth

/** Space between the screen's safe area and the map controls. */
internal val MapControlMargin = Space.lg

/** Size of the round buttons on the map, and of the area picker's bar. */
internal val TopControlSize = TouchTarget

/** Between the round buttons, and between the controls riding on a sheet and its top edge. */
internal val MapButtonGap = Space.md

/** The line of the credits chip and My location: the panel beside the map ends above it. */
private val BottomControlsHeight = TouchTarget

/**
 * The round buttons and the map's tools beside the search bar, as the live map has them: plain
 * state, so screenshots need no map. [connected] false shows the offline icon in the bar and the
 * hint "Search offline" ([to.pubky.maps.net.rememberConnected]); [onOfflineIcon] is its tap.
 * [zoomButtons] is Settings' switch (they show anyway while an assistive service is on). [following]:
 * the map follows the user's location (My location filled). [bearing] is the map's turn in degrees,
 * read only where the compass draws it. [scaleBar] is the map's scale bar, shown while the zoom
 * changes; null where there is no map (screenshots).
 */
data class MapControlsUi(
    val connected: Boolean = true,
    val onOfflineIcon: () -> Unit = {},
    val zoomButtons: Boolean = false,
    val onZoomIn: () -> Unit = {},
    val onZoomOut: () -> Unit = {},
    val following: Boolean = false,
    val bearing: () -> Float = { 0f },
    val onNorthUp: () -> Unit = {},
    val scaleBar: (@Composable () -> Unit)? = null,
)

/**
 * The place page in the map screen: [sheet] at the bottom of a phone (in the [SheetFrame] the screen
 * gives it: the room under the search bar, the controls riding on it, the snackbars), [panel] beside
 * the map on a wide screen. [full] is true while the phone sheet takes the whole screen. With [bar]
 * (the route panel of the place's directions) that takes the search bar's place while the page shows,
 * and the sheet's and the panel's room starts under it. [shows] says what the slot shows (a place, its
 * directions, a departure's run, a transit line, a track), compared by value: a new one closes an open
 * Layers panel, as a sheet newly opening does; null where a test does not tell.
 */
class PlacePageSlot(
    val full: Boolean,
    val sheet: @Composable (frame: SheetFrame) -> Unit,
    val panel: @Composable (modifier: Modifier) -> Unit,
    val bar: (@Composable (modifier: Modifier) -> Unit)? = null,
    val composerOpen: Boolean = false,
    val composer: (@Composable (snackbars: @Composable () -> Unit) -> Unit)? = null,
    val shows: Any? = null,
)

/** What the map screen shows of search: plain state, so screenshots need no network. */
data class MapSearch(
    val state: SearchState,
    val recents: List<RecentSearch>,
    /** The user's last known position, for distances; null when unknown. */
    val userLocation: GeoPoint?,
    val actions: SearchActions,
    /** The sources of search's results (Photon, OpenStreetMap), named under the results. */
    val credits: List<AttributionLink> = emptyList(),
    /** The time, for whether results are open now (each at its own place); null shows no opening hours. */
    val now: PlaceClock? = null,
    /** Preview photos and star ratings for spots in the Overnight view, keyed by `PlaceRef.uri`. */
    val overnightExtras: Map<String, OvernightSpotExtras> = emptyMap(),
)

/**
 * The search for one end of a route, opened from the route panel
 * ([to.pubky.maps.routing.DirectionsUi.onChooseOther], `onChoosePlace`), with the words its empty bar
 * says ("Choose start"). [onYourLocation] routes from (to, swapped) the user's position again; null
 * where the route already does, or the end searched for is the place's.
 */
data class StartSearch(
    val search: MapSearch,
    val hint: String,
    val onYourLocation: (() -> Unit)? = null,
    val onChooseOnMap: (() -> Unit)? = null,
    val onOvernightNearEvening: (() -> Unit)? = null,
)

/** Top prompt shown over the map while picking a route end or stop on the map. */
data class RoutePickPrompt(
    val title: String,
    val onBack: () -> Unit,
)

/**
 * **Add a spot** in the Overnight view, for a place to sleep that the map does not have yet: [onStart]
 * puts a pin in the middle of the map, which the user moves the map under. While [picking], the bar
 * says so with [onBack], and **Pick this spot** gives [onPick] the point under the pin's tip, in the
 * map's dp.
 */
data class AddSpotUi(
    val picking: Boolean,
    val onStart: () -> Unit,
    val onBack: () -> Unit,
    val onPick: (DpOffset) -> Unit,
)

/** What the bar says while the pin of [AddSpotUi] is placed. */
const val ADD_SPOT_PROMPT = "Move the map to put the pin on the spot"

/** The button that takes the point under the pin of [AddSpotUi]. */
const val PICK_THIS_SPOT = "Pick this spot"

/**
 * The map screen: [map] fills the screen, the controls sit on top of it inside the safe area. The
 * search bar top start with Settings beside it (with a dot while [updateReady]), my location bottom
 * end with the data credits under it in the bottom start corner, and the sheet of [placePage], else
 * of [collection], else of [track], at the bottom of a phone with Layers, my location and the credits riding on it (a panel
 * on a wide screen). A soft scrim under the status bar
 * keeps its icons readable. [missing] parts of the app (a service whose every server failed) show
 * in the notice chip under the bar. Search: typing opens a full-screen page on
 * a phone and a panel beside the map on a wide screen; results show as pins and in a list (a sheet
 * at the bottom on a phone, the panel on a wide screen). [search] is null where search is not
 * available. While [areaPicker] is set, the map shows only the area picker over it. While a place
 * page or a phone's search results sheet shows, [onUncoveredMap] is given the part of the map it
 * leaves in view (under the search bar and the notices under it, above the sheet and the controls
 * riding on it, or beside the panel and above the credits), in the map's dp; null while none shows.
 * [onSheetAtTop] is told whether the
 * phone sheet is at its top stop. While a track's sheet shows, [onCardCover] is given how high it and
 * the controls riding on it (my location, the credits) cover the map from its bottom edge where it
 * rests, as they are laid out at the font size the phone uses; null while none shows.
 */
@Composable
fun MapScreen(
    attribution: List<AttributionLink>,
    mapUnavailable: Boolean,
    onRetryMap: () -> Unit,
    onMyLocation: () -> Unit,
    onOpenYou: () -> Unit,
    modifier: Modifier = Modifier,
    you: AccountUser? = null,
    updateReady: Boolean = false,
    missing: Set<ServicePart> = emptySet(),
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    /** An open track's sheet or panel, shown while no place page or collection is. */
    track: PlacePageSlot? = null,
    /** An open collection's sheet or panel, shown while no place page is. */
    collection: PlacePageSlot? = null,
    /** A tapped transit line's sheet or panel, shown while no place page is. */
    transitRoute: PlacePageSlot? = null,
    search: MapSearch? = null,
    placePage: PlacePageSlot? = null,
    areaPicker: AreaPickerUi? = null,
    onUncoveredMap: (DpRect?) -> Unit = {},
    onSheetAtTop: (Boolean) -> Unit = {},
    onCardCover: (Dp?) -> Unit = {},
    /** A route guiding the user: the map shows only its banner and bar, no search or place page. */
    guidance: GuidanceUi? = null,
    /** Planned-route along-route overnight search shown before Start; null while closed. */
    plannedAlongSearch: to.pubky.maps.routing.GuidanceSearchUi? = null,
    /** The layers the map can draw; null shows no Layers button. */
    layers: MapLayersUi? = null,
    /** The search for one end of the open directions, over route planning; null while closed. */
    startSearch: StartSearch? = null,
    /** When non-null, hides the route panel/sheet and prompts the user to tap a place or drop a pin. */
    routePickPrompt: RoutePickPrompt? = null,
    /** The Overnight view's Add a spot; null where it is not offered. */
    addSpot: AddSpotUi? = null,
    /** The credits of what the map shows, for the Map data panel; null: the map style's [attribution] alone. */
    mapData: MapDataUi? = null,
    controls: MapControlsUi = MapControlsUi(),
    /** Whether the map is turned or tilted, shared with the live map. */
    chrome: MapChromeState = rememberMapChromeState(),
    /** Offline mode and the downloaded regions; null where there are none. */
    regions: MapRegionsUi? = null,
    /** Whether the Map data panel is open: the credits chip opens it, and so may the caller (the route sheet's More). */
    mapDataShown: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    /** An update offered in the notice chip ("Update ready"); null while none is. */
    update: UpdateNotice? = null,
    /** The list of missing parts' Try again ([to.pubky.maps.status.ServiceHealth.tryAgain]). */
    onTryAgain: () -> Unit = {},
    /** The parts Try again asked that have not answered yet ([to.pubky.maps.status.ServiceHealth.retrying]). */
    retrying: Set<ServicePart> = emptySet(),
    /** The missing parts currently waiting out a rate-limit cooldown ([to.pubky.maps.status.ServiceHealth.busy]). */
    busyServices: Set<ServicePart> = emptySet(),
    /** Which fallback source supplies the map's Pubky places while [ServicePart.Pinakes] is missing. */
    pinakesFallback: MapPlacesFallback? = null,
    /** Selected foraging grid cell forecast, opened when tapping a foraging badge on the map. */
    foragingCell: to.pubky.maps.place.ForagingForecast? = null,
    foragingForest: to.pubky.maps.place.ForagingForest? = null,
    foragingForestSummary: to.pubky.maps.place.ForestSummary? = null,
    foragingFind: to.pubky.maps.place.ForagingFindArea? = null,
    foragingCellFinds: List<to.pubky.maps.place.ForagingFindArea> = emptyList(),
    foragingFindsUnreachable: Boolean = false,
    onRetryForagingFinds: (() -> Unit)? = null,
    onShareForagingFind: (() -> Unit)? = null,
    foragingPicker: ForagingGridPickerUi? = null,
    onOpenForagingPlace: ((to.pubky.maps.place.PlaceRef) -> Unit)? = null,
    foragingRegion: to.pubky.maps.place.CellRegionLookup? = null,
    mushroomPickingBans: Boolean = true,
    onOpenMushroomPickingBans: () -> Unit = {},
    foragingNow: kotlin.time.Instant? = null,
    foragingCredits: List<AttributionLink> = emptyList(),
    onCloseForagingCell: () -> Unit = {},
    /** Selected emission zone tapped on the map when the optional Emission zones layer is active. */
    emissionZone: MapEmissionZoneDetail? = null,
    onCloseEmissionZone: () -> Unit = {},
    /** An open map theme (e.g. Nature) taking the top bar and bottom sheet/panel while active. */
    theme: MapThemeUi? = null,
    /** A small passive note shown above the credits chip (e.g. "No sharper imagery here" past zoom 14 on Sentinel-2). */
    imageryNote: String? = null,
    /** Status notice for the detail layer switched on last while it draws nothing. */
    layerNotice: MapNotice.LayerStatus? = null,
    onTapLayerNotice: (MapNotice.LayerStatus) -> Unit = {},
    onDismissLayerNotice: (MapNotice.LayerStatus) -> Unit = {},
    map: @Composable () -> Unit,
) {
    // Kept on rotation, as Google Maps keeps its Layers sheet open; closed when guidance, the area
    // picker or a phone's sheet or search page takes the map (a rotation to portrait beside a place or
    // the search, a link opening a place), so it does not come back over the map after them and the
    // map's messages have one host.
    var layersOpen by rememberSaveable { mutableStateOf(false) }
    // The Map data panel, opened from the credits chip: over everything, the area picker and guidance too.
    var mapDataOpen by mapDataShown
    // The offline icon's sheet; closed, like the layers, when something else takes the map.
    var offlineOpen by rememberSaveable { mutableStateOf(false) }
    // The list of missing parts the chip opens; over guidance too, as Map data.
    var missingOpen by rememberSaveable { mutableStateOf(false) }
    // A swipe on the missing-parts chip puts away the parts missing at that moment, until the app starts
    // again; a part that comes back leaves the set, so it raises the chip again when it goes missing again.
    var dismissedParts by rememberSaveable(saver = PartsSaver) { mutableStateOf(emptySet()) }
    LaunchedEffect(missing) { dismissedParts = dismissedParts intersect missing }
    // The missing parts the chip names; the open results say themselves when Pubky places do not answer.
    val chipParts =
        partsOnTheChip(
            missing,
            resultsSayPubkyPlaces =
                search != null && search.state.mode != SearchMode.Idle && search.state.pinakes == SourceState.Unreachable,
        )
    val pickingMode = areaPicker != null || foragingPicker != null
    val plannedAlongShown = plannedAlongSearch != null && guidance == null && !pickingMode
    // The pin of Add a spot takes the Overnight view's place: its bar the search bar's, its button the card's.
    // A page that opens meanwhile (a link) ends the pick and shows: it is never left hidden under the pin.
    val pageOpen = placePage != null || transitRoute != null || collection != null || track != null
    val spotPicking = addSpot?.picking == true && !pageOpen && !pickingMode && guidance == null && !plannedAlongShown
    val endPick by rememberUpdatedState(addSpot?.onBack)
    LaunchedEffect(pageOpen, addSpot?.picking) { if (pageOpen && addSpot?.picking == true) endPick?.invoke() }
    val mapTaken = guidance != null || pickingMode || plannedAlongShown
    LaunchedEffect(mapTaken) {
        if (mapTaken) {
            layersOpen = false
            offlineOpen = false
        }
    }
    // Offline mode and a phone without a connection look the same on the map: the offline icon in
    // the bar and the hint "Search offline"; no list of missing parts.
    val offline = !controls.connected || regions?.offlineMode == true
    val searchHint = if (offline) SEARCH_OFFLINE_HINT else SEARCH_HINT
    // What the list says to check when no search server answers.
    val searchReach =
        when {
            regions?.offlineMode == true -> SearchReach.OfflineMode
            !controls.connected -> SearchReach.NoConnection
            else -> SearchReach.Online
        }
    // The sheet says why the map is offline: once it is not (Offline mode turned off while online,
    // or the connection back), the sheet goes with the icon that opened it.
    LaunchedEffect(offline) { if (!offline) offlineOpen = false }
    // Offline, no missing part is named and Try again cannot reach anything: the list goes with the chip.
    // A map picker takes the whole map: the list goes, as the other sheets do.
    LaunchedEffect(offline, pickingMode) { if (offline || pickingMode) missingOpen = false }
    val zoomShown = zoomButtonsShown(controls.zoomButtons, rememberAssistiveService())
    val dataUi = mapData ?: MapDataUi(attribution)
    val openMapData = { mapDataOpen = true }
    // The screen as laid out, to measure from its bottom edge how high the place card covers the map.
    BoxWithConstraints(modifier.fillMaxSize()) {
        val wide = maxWidth >= SidePanelMinWidth
        val panelWidth = sidePanelWidth(maxWidth)
        val mode = search?.state?.mode ?: SearchMode.Idle
        // A place's page, else a tapped transit line's, else a collection's, else an open track's: one sheet or panel at a time.
        val page =
            if (routePickPrompt != null || plannedAlongShown || spotPicking) {
                null
            } else {
                placePage ?: transitRoute ?: collection ?: track ?: theme?.slot
            }
        val overnightShown =
            routePickPrompt == null &&
                !plannedAlongShown &&
                !spotPicking &&
                search != null &&
                mode == SearchMode.Results &&
                search.state.overnightView &&
                page == null
        val sheetShown =
            routePickPrompt == null &&
                !plannedAlongShown &&
                search != null &&
                !wide &&
                mode == SearchMode.Results &&
                !search.state.overnightView &&
                page == null
        val pageSheet = page != null && !wide
        val pagePanel = page != null && wide
        val overnightSkeleton = overnightShown && showsSkeleton(search.state)
        var overnightCardHeight by remember { mutableStateOf(0.dp) }
        if (!overnightShown || overnightSkeleton) overnightCardHeight = 0.dp
        val screenHeight = maxHeight
        val screenWidth = maxWidth
        val report by rememberUpdatedState(onUncoveredMap)
        // The notices under the bar cover the map: the room starts under them (0 dp tall when none shows).
        var bannersHeight by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current
        // The route panel of a place's directions takes the search bar's place: what is under the bar
        // (the notices, the side panel, a sheet's top stop) starts under the panel, as high as it is
        // measured. The last one stays while it slides away.
        // (Not taken away for guidance: what the map shows outside it fades out as it is.)
        val routeBar: (@Composable (modifier: Modifier) -> Unit)? =
            when {
                pickingMode || plannedAlongShown -> {
                    null
                }

                routePickPrompt != null -> {
                    { mod -> PickPromptBar(routePickPrompt.title, routePickPrompt.onBack, mod) }
                }

                spotPicking -> {
                    { mod -> PickPromptBar(ADD_SPOT_PROMPT, addSpot.onBack, mod) }
                }

                else -> {
                    page?.bar
                }
            }
        val searchPage = search != null && !wide && mode == SearchMode.Editing
        var keptRouteBar by remember { mutableStateOf(routeBar) }
        if (routeBar != null) keptRouteBar = routeBar
        var routeBarHeight by remember { mutableStateOf(0.dp) }
        var searchBarHeight by remember { mutableStateOf(0.dp) }
        val barHeight =
            when {
                routeBar != null && routeBarHeight > 0.dp -> routeBarHeight
                (theme != null || (search != null && !searchPage)) && searchBarHeight > 0.dp -> searchBarHeight
                else -> SearchBarHeight
            }
        val underBar by animateDpAsState(barHeight + Space.sm, Motion.spatial(), label = "under the bar")
        // The notices: one chip at a time, by priority (MapNotices.kt).
        val notices =
            shownNotices(
                mapUnavailable = mapUnavailable,
                offline = offline,
                connected = controls.connected,
                regions = regions != null,
                region = regions?.notice,
                // Not over the pin of Add a spot: moving the map there places the pin, it asks for no search.
                searchThisArea = search != null && search.state.canSearchThisArea && page == null && !spotPicking,
                missing = chipParts,
                dismissedParts = dismissedParts,
                update = update != null,
                layerStatus = layerNotice,
            )
        val noticeActions =
            NoticeActions(
                onRetryMap = onRetryMap,
                onOpenOfflineMaps = regions?.onOpenOfflineMaps ?: {},
                onFixPosition = guidance?.onFixPosition ?: {},
                onRegionTap = regions?.onNoticeTap ?: {},
                onDismissRegion = regions?.onDismissNotice ?: {},
                onSearchThisArea = search?.actions?.onSearchThisArea ?: {},
                onTapLayerStatus = { layerNotice?.let(onTapLayerNotice) },
                onDismissLayerStatus = { layerNotice?.let(onDismissLayerNotice) },
                onOpenMissing = { missingOpen = true },
                onDismissMissing = { dismissedParts = dismissedParts + chipParts },
                onInstallUpdate = update?.onInstall ?: {},
                onDismissUpdate = update?.onDismiss ?: {},
            )
        val roomTop = uncoveredMapTop(WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding(), bannersHeight, barHeight)
        // The phone sheet's room is known only once the sheet is placed (it reports it then).
        val panelRoom =
            when {
                pagePanel && !pickingMode -> {
                    panelUncoveredMap(maxWidth, maxHeight, roomTop, panelWidth, LocalLayoutDirection.current)
                }

                overnightShown && !overnightSkeleton && !pickingMode && overnightCardHeight > 0.dp -> {
                    val bottomInset = WindowInsets.safeDrawing.asPaddingValues().calculateBottomPadding()
                    val uncoveredBottom =
                        (
                            maxHeight -
                                bottomInset -
                                MapControlMargin -
                                overnightCardHeight -
                                MapButtonGap -
                                BottomControlsHeight
                        ).coerceAtLeast(roomTop)
                    DpRect(left = 0.dp, top = roomTop, right = maxWidth, bottom = uncoveredBottom)
                }

                else -> {
                    null
                }
            }
        if ((!pageSheet && !sheetShown) || pickingMode) SideEffect { report(panelRoom) }
        val sheetAtTop = pageSheet && !pickingMode && page.full
        // A phone's results or place sheet raised over a notice under the search bar or the "Search this
        // area" pill covers it: TalkBack skips each one while the sheet's top edge is at or above its own
        // (the sheet runs to the bottom, so it covers it whole). Compose's own check of covered nodes
        // counts only the sheet's handle and rows, not the empty part under a short list. By the edges,
        // not the stop: a short place page's top stop ends low on the screen, under the notices. In the
        // root's pixels; the sheet's is infinite while no sheet is there.
        var sheetTop by remember { mutableFloatStateOf(Float.POSITIVE_INFINITY) }
        var chipTop by remember { mutableFloatStateOf(0f) }
        var pillTop by remember { mutableFloatStateOf(0f) }
        val chipCovered by remember { derivedStateOf { sheetTop.isFinite() && sheetTop <= chipTop } }
        val pillCovered by remember { derivedStateOf { sheetTop.isFinite() && sheetTop <= pillTop } }
        // Given only to the sheet that stays: one that fades out after its state is gone is laid out once
        // more, and its old top written back would keep the notices out of TalkBack's reach for good.
        val reportsSheetTop = Modifier.onGloballyPositioned { sheetTop = it.positionInRoot().y }
        if (sheetShown || pageSheet) DisposableEffect(pageSheet) { onDispose { sheetTop = Float.POSITIVE_INFINITY } }
        val reportAtTop by rememberUpdatedState(onSheetAtTop)
        SideEffect { reportAtTop(sheetAtTop) }
        // The card with the controls over it shows in the bottom column below (its height is reported
        // once my location is placed over it); elsewhere nothing covers the map as a card does.
        val reportCover by rememberUpdatedState(onCardCover)
        val trackSheet =
            placePage == null &&
                transitRoute == null &&
                collection == null &&
                track != null &&
                pageSheet &&
                !pickingMode &&
                guidance == null
        if (!trackSheet) SideEffect { reportCover(null) }
        map()
        // The pin of Add a spot stands in the middle of the map, its tip on the point it picks; the map moves under it.
        // A plain dropped pin (a dot, not a bed), so it is told apart from the Overnight results' pins under it.
        if (spotPicking) {
            Image(
                painter = rememberVectorPainter(remember { pinIcon(PlaceKind.Other, MapColors.Pin) }),
                contentDescription = null,
                modifier = Modifier.align(Alignment.Center).offset(y = -SpotPinSize.height / 2).size(SpotPinSize),
            )
        }
        val buttons =
            MapButtons(
                turned = chrome.turned,
                controls = controls,
                zoomShown = zoomShown,
                onMyLocation = onMyLocation,
                layers = layers,
                onOpenLayers = { layersOpen = true },
                onAddSpot = addSpot?.onStart?.takeIf { overnightShown },
            )
        val closePanels = searchPage || startSearch != null
        val composerShown = placePage?.composer != null && placePage.composerOpen && !pickingMode && guidance == null && !closePanels
        val foragingOpen = theme == null && (foragingCell != null || foragingForest != null || foragingFind != null)
        // Layers has no shade: the credits and missing-parts chips, a foraging badge and a wide place
        // panel's composer stay in reach under it. Whatever of them opens closes Layers, so two sheets
        // never stack and Back closes the one on top.
        val sheetOverLayers = mapDataOpen || missingOpen || foragingOpen || composerShown
        LaunchedEffect(sheetOverLayers) { if (sheetOverLayers) layersOpen = false }
        // What the place page, transit line, collection or track shows: another one opening (a pin, a
        // line or Directions tapped beside the unshaded panel) closes Layers, though the kind of part stays.
        val pageShows = page?.shows
        val phoneSheet =
            when {
                sheetShown -> MapPart.Results
                pageSheet -> MapPart.Page
                else -> MapPart.None
            }
        val layersShown = layers != null && layersOpen && !mapTaken && !closePanels
        val offlineShown = regions != null && offlineOpen && !mapTaken && !closePanels
        val snackbarOwner =
            when {
                foragingOpen -> SnackbarOwner.Foraging
                mapDataOpen -> SnackbarOwner.MapData
                missingOpen -> SnackbarOwner.MissingServices
                pickingMode -> SnackbarOwner.Picker
                guidance != null -> SnackbarOwner.Guidance
                plannedAlongShown -> SnackbarOwner.PlannedAlong
                startSearch != null && !wide -> SnackbarOwner.StartSearch
                searchPage -> SnackbarOwner.SearchPage
                composerShown -> SnackbarOwner.Composer
                layersShown -> SnackbarOwner.Layers
                offlineShown -> SnackbarOwner.Offline
                else -> SnackbarOwner.Map
            }
        // Under an open Map data panel nothing else is in TalkBack's reach, as under a modal sheet.
        // The list of missing parts covers guidance too: nothing under it is in TalkBack's reach.
        Box(
            Modifier.fillMaxSize().then(
                if (mapDataOpen || missingOpen ||
                    foragingOpen
                ) {
                    Modifier.clearAndSetSemantics {}
                } else {
                    Modifier
                },
            ),
        ) {
            if (areaPicker != null) {
                AreaPickerOverlay(
                    areaPicker,
                    attribution,
                    onOpenMapData = openMapData,
                    snackbars = { if (snackbarOwner == SnackbarOwner.Picker) PanelSnackbars(snackbarHostState) },
                )
            } else if (foragingPicker != null) {
                ForagingGridPickerOverlay(
                    foragingPicker,
                    attribution,
                    onOpenMapData = openMapData,
                    onOpenMushroomPickingBans = onOpenMushroomPickingBans,
                    snackbars = { if (snackbarOwner == SnackbarOwner.Picker) PanelSnackbars(snackbarHostState) },
                )
            } else {
                // What the map shows outside guidance (the bar or the route panel, the sheets, the buttons)
                // fades out when a route starts guiding and back in when it ends, as the banner and the
                // bar slide in and out over it.
                AnimatedVisibility(
                    visible = guidance == null && !plannedAlongShown,
                    enter = fadeIn(Motion.effects()),
                    exit = fadeOut(Motion.effectsFast()),
                ) {
                    // A phone sheet newly opening (turning to portrait beside a panel, a link opening a
                    // place) or showing something else (another place, a link's place once read, Directions
                    // or a run opened or closed), a full-screen search page or end search closes an
                    // already-open Layers or offline panel. Tapping Layers while a peeking or half sheet is
                    // already open opens the panel over the sheet.
                    LaunchedEffect(phoneSheet, pageShows) {
                        if (phoneSheet != MapPart.None) {
                            layersOpen = false
                            offlineOpen = false
                        }
                    }
                    LaunchedEffect(closePanels) {
                        if (closePanels) {
                            layersOpen = false
                            offlineOpen = false
                        }
                    }
                    // A page over the whole map: the controls under it are out of TalkBack's reach too.
                    val pageOverMap = searchPage
                    // The search for an end of the route covers the whole phone, and the panels of a wide
                    // screen: what is under it is out of TalkBack's reach.
                    // On a wide screen they also fade out under it: their shadows would show past its edge.
                    val underSearchAlpha by animateFloatAsState(
                        if (startSearch != null && wide) 0f else 1f,
                        Motion.effects(),
                        label = "under the end search",
                    )
                    val underStartSearch =
                        if (startSearch != null) {
                            Modifier.clearAndSetSemantics {}.graphicsLayer { alpha = underSearchAlpha }
                        } else {
                            Modifier.graphicsLayer { alpha = underSearchAlpha }
                        }
                    val searchPanel =
                        search != null &&
                            wide &&
                            (mode == SearchMode.Editing || (mode == SearchMode.Results && !search.state.overnightView))
                    val wideEditing = search != null && wide && mode == SearchMode.Editing
                    // On a wide screen a place or the search newly opening in the side panel (a pin or the
                    // search bar tapped beside the unshaded Layers panel) closes Layers too, as a phone's sheet does.
                    val widePanel =
                        when {
                            !wide -> MapPart.None
                            page != null -> MapPart.Page
                            searchPanel -> MapPart.Results
                            else -> MapPart.None
                        }
                    LaunchedEffect(widePanel, pageShows) {
                        if (widePanel != MapPart.None) {
                            layersOpen = false
                            offlineOpen = false
                        }
                    }
                    // Switching open results to typing on a wide screen keeps widePanel at Results, so
                    // watch Editing itself so Layers does not stay beside the typing panel.
                    LaunchedEffect(wideEditing) {
                        if (wideEditing) {
                            layersOpen = false
                            offlineOpen = false
                        }
                    }
                    // What each part showed while it was the one on screen: it fades out with that, not with
                    // the state search or the place went on to (a closed search is an empty one).
                    val kept = remember { KeptParts() }
                    if (search != null) {
                        if (searchPage) kept.searchPage = search else kept.bar = search
                        if (sheetShown) kept.results = search
                        if (searchPanel) kept.panel = search
                    }
                    if (page != null) kept.page = page
                    kept.sheets.see(phoneSheet)
                    // Under an open Layers, offline or composer sheet nothing behind it (including any phone sheet)
                    // is in TalkBack's reach. Layers has no shade, so a finger still moves the map; TalkBack has
                    // the panel to itself until Back or the handle's Close.
                    Box(
                        Modifier.fillMaxSize().then(
                            if (layersShown || offlineShown ||
                                composerShown
                            ) {
                                Modifier.clearAndSetSemantics {}
                            } else {
                                Modifier
                            },
                        ),
                    ) {
                        StatusBarScrim()
                        // One scope for everything that grows into something else: the bar into the search page, a
                        // result's row into the place's header.
                        SharedTransitionLayout(Modifier.fillMaxSize()) {
                            val shared = this
                            BoxWithConstraints(
                                Modifier
                                    .fillMaxSize()
                                    // Under a full-screen search page or open modal panel the controls are out of TalkBack's reach.
                                    .then(
                                        if (mapDataOpen || missingOpen || foragingOpen || pageOverMap) {
                                            Modifier.clearAndSetSemantics {}
                                        } else {
                                            Modifier
                                        },
                                    ).then(if (wide) Modifier else underStartSearch)
                                    .windowInsetsPadding(WindowInsets.safeDrawing)
                                    .padding(MapControlMargin),
                            ) {
                                // The bar takes the width a phone has; on a wide screen it keeps the panel's width.
                                val barWidth =
                                    if (wide &&
                                        (search != null || theme != null)
                                    ) {
                                        Modifier.width(panelWidth)
                                    } else {
                                        Modifier.fillMaxWidth()
                                    }
                                AnimatedVisibility(
                                    // The route panel takes the bar's place: the bar fades out as the panel slides in.
                                    visible = routeBar == null,
                                    // Without search, Settings alone keeps the screen's top end.
                                    modifier = Modifier.align(Alignment.TopStart).then(barWidth),
                                    enter = slideInVertically(Motion.spatial()) { -it } + fadeIn(Motion.effects()),
                                    exit = slideOutVertically(Motion.spatial()) { -it } + fadeOut(Motion.effects()),
                                ) {
                                    if (theme != null) {
                                        ThemeBar(
                                            theme = theme,
                                            offline = offline,
                                            offlineMode = regions?.offlineMode == true,
                                            onOfflineClick =
                                                if (regions != null) {
                                                    {
                                                        layersOpen = false
                                                        offlineOpen = true
                                                    }
                                                } else {
                                                    controls.onOfflineIcon
                                                },
                                            modifier = Modifier.onSizeChanged { searchBarHeight = with(density) { it.height.toDp() } },
                                        )
                                    } else if (search == null) {
                                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
                                            if (you != null) {
                                                YouMapButton(
                                                    user = you,
                                                    updateReady = updateReady,
                                                    onClick = onOpenYou,
                                                )
                                            } else {
                                                MapButton(
                                                    icon = AppIcons.AccountCircle,
                                                    contentDescription = youLabel(updateReady),
                                                    onClick = onOpenYou,
                                                    badge = updateReady,
                                                )
                                            }
                                        }
                                    } else {
                                        // While a phone types, the bar has grown into the search page, which has the
                                        // only search field; it comes back out of the page when search leaves it.
                                        AnimatedVisibility(
                                            visible = !searchPage,
                                            enter = EnterTransition.None,
                                            exit = ExitTransition.None,
                                        ) {
                                            val staying = transition.targetState == EnterExitState.Visible
                                            val shownSearch = search.takeIf { staying } ?: kept.bar ?: search
                                            InPart(shared, this) {
                                                SearchBar(
                                                    state = shownSearch.state,
                                                    actions = shownSearch.actions,
                                                    modifier =
                                                        Modifier
                                                            .sharedBoundsOf(SEARCH_BAR_BOUNDS, pillShape(SearchBarHeight))
                                                            .onSizeChanged { searchBarHeight = with(density) { it.height.toDp() } },
                                                    hint = searchHint,
                                                    // The page's field has the focus once the bar has grown into it.
                                                    takesFocus = staying,
                                                    endActions = {
                                                        if (offline) {
                                                            // With the regions, the icon opens the offline sheet; without, the route says why.
                                                            IconButton(
                                                                onClick =
                                                                    if (regions !=
                                                                        null
                                                                    ) {
                                                                        (
                                                                            {
                                                                                // One sheet at the bottom: Layers has no shade to keep this icon from a finger.
                                                                                layersOpen = false
                                                                                offlineOpen = true
                                                                            }
                                                                        )
                                                                    } else {
                                                                        controls.onOfflineIcon
                                                                    },
                                                            ) {
                                                                Icon(
                                                                    AppIcons.CloudOff,
                                                                    contentDescription =
                                                                        if (regions?.offlineMode ==
                                                                            true
                                                                        ) {
                                                                            "Offline mode is on"
                                                                        } else {
                                                                            "No connection"
                                                                        },
                                                                )
                                                            }
                                                        }
                                                        YouInBar(you, updateReady, onOpenYou)
                                                    },
                                                )
                                            }
                                        }
                                    }
                                }
                                // Route planning: the panel slides down from the top and fades in, in the bar's place and
                                // as wide as it (the side panel's width on a wide screen).
                                AnimatedVisibility(
                                    visible = routeBar != null,
                                    modifier =
                                        Modifier
                                            .align(Alignment.TopStart)
                                            .then(if (wide) Modifier.width(panelWidth) else Modifier.fillMaxWidth())
                                            .then(underStartSearch),
                                    enter = slideInVertically(Motion.spatial()) { -it } + fadeIn(Motion.effects()),
                                    exit = slideOutVertically(Motion.spatial()) { -it } + fadeOut(Motion.effectsFast()),
                                ) {
                                    (routeBar ?: keptRouteBar)?.invoke(
                                        Modifier.onSizeChanged { routeBarHeight = with(density) { it.height.toDp() } },
                                    )
                                }
                                val panelShown = searchPanel || pagePanel
                                // The Overnight view's filters: on a wide screen beside the bar (as Google Maps'
                                // chips sit beside its box), scrolling out to the screen's end edge where they do not
                                // all fit; on a phone under the bar, scrolling out to both edges.
                                if (overnightShown && wide) {
                                    Box(
                                        modifier =
                                            Modifier
                                                .align(Alignment.TopStart)
                                                .fillMaxWidth()
                                                .height(barHeight)
                                                .padding(start = panelWidth + MapControlMargin),
                                        contentAlignment = Alignment.CenterStart,
                                    ) {
                                        OvernightFilterIconRow(
                                            filters = search.state.filters.overnight,
                                            includeNoCampsites = search.state.offersNoCampsitesFilter,
                                            includeStaySpotFilters = search.state.offersStaySpotFilters,
                                            onToggle = search.actions.onToggleOvernightFilter,
                                            // As wide as the filters: the rest of the top edge stays the map's to touch.
                                            modifier = Modifier.toScreenEdges(start = 0.dp, end = MapControlMargin),
                                            contentPadding = PaddingValues(end = MapControlMargin, top = Space.xs, bottom = Space.xs),
                                        )
                                    }
                                }
                                // The notices at the top centre of the map: under the bar, beside a wide screen's panel.
                                Column(
                                    modifier =
                                        Modifier
                                            .align(Alignment.TopStart)
                                            .fillMaxWidth()
                                            .padding(top = underBar)
                                            .padding(start = if (panelShown) panelWidth + MapControlMargin else 0.dp)
                                            .onSizeChanged { bannersHeight = with(density) { it.height.toDp() } },
                                ) {
                                    if (overnightShown && !wide) {
                                        OvernightFilterIconRow(
                                            filters = search.state.filters.overnight,
                                            includeNoCampsites = search.state.offersNoCampsitesFilter,
                                            includeStaySpotFilters = search.state.offersStaySpotFilters,
                                            onToggle = search.actions.onToggleOvernightFilter,
                                            modifier =
                                                Modifier
                                                    .toScreenEdges(
                                                        start = MapControlMargin,
                                                        end = MapControlMargin,
                                                    ).fillMaxWidth(),
                                            contentPadding = PaddingValues(horizontal = MapControlMargin, vertical = Space.xs),
                                        )
                                        if (notices.chip != null || notices.searchThisAreaUnder) {
                                            Spacer(Modifier.height(Space.sm))
                                        }
                                    }
                                    Column(
                                        modifier = Modifier.align(Alignment.CenterHorizontally).widthIn(max = 480.dp),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        // The one chip: the notice of the highest priority, with "Search this area" under a
                                        // priority 1 one. A sheet raised over a chip covers it: TalkBack does not reach it there either.
                                        NoticePlace(
                                            notices.chip,
                                            noticeActions,
                                            Modifier.underSheet(chipCovered) { chipTop = it },
                                        )
                                        NoticePlace(
                                            MapNotice.SearchThisArea.takeIf { notices.searchThisAreaUnder },
                                            noticeActions,
                                            Modifier.underSheet(pillCovered) { pillTop = it },
                                            gapAbove = Space.sm,
                                        )
                                    }
                                }
                                // The one panel beside the map of a wide screen: search, its results and the place's
                                // page change inside it. As high as its content, at most down to the screen's margin
                                // over the bottom edge (a list ends over the credits and My location beside it).
                                val panel =
                                    when {
                                        pagePanel -> MapPart.Page
                                        searchPanel -> MapPart.Results
                                        else -> MapPart.None
                                    }
                                // Under the bar, or under the route panel in its place.
                                val panelMaxHeight = maxHeight - underBar
                                AnimatedContent(
                                    targetState = panel,
                                    modifier = Modifier.align(Alignment.TopStart).padding(top = underBar).width(panelWidth),
                                    transitionSpec = {
                                        (fadeIn(Motion.effects()) togetherWith fadeOut(Motion.effects()))
                                            .using(SizeTransform(clip = false) { _, _ -> Motion.spatial() })
                                    },
                                    label = "panel",
                                ) { part ->
                                    // What shows now is read as it is; the kept copy only while it fades out.
                                    val staying = transition.targetState == EnterExitState.Visible
                                    InPart(shared, this) {
                                        when (part) {
                                            MapPart.Page -> {
                                                (page.takeIf { staying } ?: kept.page)?.panel(
                                                    Modifier.fillMaxWidth().heightIn(max = panelMaxHeight).then(underStartSearch),
                                                )
                                            }

                                            MapPart.Results -> {
                                                (search.takeIf { staying } ?: kept.panel)?.let { shownSearch ->
                                                    SearchPanel(
                                                        shownSearch,
                                                        Modifier.fillMaxWidth().heightIn(
                                                            max =
                                                                panelMaxHeight - BottomControlsHeight - MapControlMargin,
                                                        ),
                                                        reach = searchReach,
                                                    )
                                                }
                                            }

                                            MapPart.None -> {}
                                        }
                                    }
                                }
                                // Bottom up: the place card, then the credits and the round buttons above it, then
                                // snackbars. With the results sheet they ride on its top edge instead.
                                if (!sheetShown && !pageSheet && !plannedAlongShown) {
                                    Column(
                                        modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                    ) {
                                        // Beside a place, search or route-end panel, which takes the start side down to them.
                                        val wideStartSearch = wide && startSearch != null
                                        val panelStart =
                                            if (pagePanel || searchPanel || wideStartSearch) {
                                                panelWidth + MapControlMargin
                                            } else {
                                                0.dp
                                            }
                                        BottomControls(
                                            credits = attribution,
                                            onOpenMapData = openMapData,
                                            buttons = buttons,
                                            snackbarHostState = snackbarHostState,
                                            creditsStart = panelStart,
                                            snackbarStart = if (wideStartSearch) panelWidth + MapControlMargin else 0.dp,
                                            // The open modal panel or composer shows them over itself, where they are seen and TalkBack reaches them.
                                            snackbars = snackbarOwner == SnackbarOwner.Map,
                                            imageryNote = imageryNote,
                                        )
                                        if (overnightShown) {
                                            Spacer(Modifier.height(MapButtonGap))
                                            val cardModifier =
                                                (if (wide) Modifier.widthIn(max = 480.dp) else Modifier.fillMaxWidth())
                                                    .let { base ->
                                                        if (overnightSkeleton) {
                                                            base
                                                        } else {
                                                            base.onSizeChanged {
                                                                overnightCardHeight = with(density) { it.height.toDp() }
                                                            }
                                                        }
                                                    }
                                            OvernightBottomCardPager(
                                                state = search.state,
                                                userLocation = search.userLocation,
                                                now = search.now,
                                                reach = searchReach,
                                                extrasByUri = search.overnightExtras,
                                                onFocusSpot = search.actions.onFocusOvernight,
                                                onOpenSpot = search.actions.onSelect,
                                                onDirections = search.actions.onDirections ?: search.actions.onSelect,
                                                onClearFilters = search.actions.onClearOvernightFilters,
                                                onSearchThisArea = search.actions.onSearchThisArea,
                                                onShowNearest = search.actions.onShowNearestOvernight,
                                                modifier = cardModifier,
                                                horizontalPadding = 0.dp,
                                            )
                                        }
                                        if (spotPicking) {
                                            Spacer(Modifier.height(MapButtonGap))
                                            // The middle of the screen, where the map is: the pin's tip.
                                            PickSpotBar(
                                                onPick = { addSpot.onPick(DpOffset(screenWidth / 2, screenHeight / 2)) },
                                                modifier = if (wide) Modifier.widthIn(max = 480.dp) else Modifier.fillMaxWidth(),
                                            )
                                        }
                                    }
                                }
                            }
                            // The sheet at the bottom of a phone: the results, a place or a track. One takes the
                            // other's place with a cross-fade, and a picked result's row grows into the place's header.
                            val insets = WindowInsets.safeDrawing.asPaddingValues()
                            val barInsets = WindowInsets.safeDrawing.exclude(WindowInsets.ime).asPaddingValues()
                            // A sheet's top stop is under the bar; a place's under the route panel while that has the bar's place.
                            val underSafeTop = insets.calculateTopPadding() + MapControlMargin
                            AnimatedContent(
                                targetState = phoneSheet,
                                modifier = Modifier.fillMaxSize(),
                                transitionSpec = { (fadeIn(Motion.effects()) togetherWith fadeOut(Motion.effects())).using(null) },
                                label = "sheet",
                            ) { part ->
                                val staying = transition.targetState == EnterExitState.Visible
                                InPart(shared, this) {
                                    val ride = remember { RideFade() }
                                    val riding: @Composable (Boolean) -> Unit = { snackbars ->
                                        Box(
                                            Modifier
                                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
                                                .padding(horizontal = MapControlMargin)
                                                .padding(bottom = MapButtonGap),
                                        ) {
                                            BottomControls(
                                                attribution,
                                                openMapData,
                                                buttons,
                                                snackbarHostState,
                                                snackbars = snackbars,
                                                ride = ride,
                                                imageryNote = imageryNote,
                                            )
                                        }
                                    }
                                    val sheetSnackbars: @Composable (Boolean) -> Unit = { sheetStaying ->
                                        if (sheetStaying && snackbarOwner == SnackbarOwner.Map) {
                                            SnackbarHost(
                                                snackbarHostState,
                                                Modifier.padding(horizontal = MapControlMargin),
                                            )
                                        }
                                    }
                                    when (part) {
                                        MapPart.Results -> {
                                            (search.takeIf { staying } ?: kept.results)?.let { shownSearch ->
                                                ResultsSheet(
                                                    rest = resultsSheetRest(shownSearch.state, shownSearch.recents),
                                                    frame =
                                                        SheetFrame(
                                                            topSpace = underSafeTop + barHeight + Space.sm,
                                                            bottomInset = barInsets.calculateBottomPadding(),
                                                            sheetModifier = if (staying) reportsSheetTop else Modifier,
                                                            above = { riding(false) },
                                                            ride = ride,
                                                            snackbars = { sheetSnackbars(staying) },
                                                            snackbarSpace = insets.calculateBottomPadding() + Space.sm,
                                                            onMapBottom = { bottom ->
                                                                if (staying && guidance == null) {
                                                                    report(DpRect(0.dp, roomTop, screenWidth, bottom))
                                                                }
                                                            },
                                                        ),
                                                ) { list, onFirstRowEnd ->
                                                    SearchList(
                                                        shownSearch.state,
                                                        shownSearch.recents,
                                                        shownSearch.userLocation,
                                                        shownSearch.actions,
                                                        contentPadding = PaddingValues(bottom = Space.sm),
                                                        now = shownSearch.now,
                                                        onFirstRowEnd = onFirstRowEnd,
                                                        listState = list,
                                                        rowsGrow = true,
                                                        reach = searchReach,
                                                    )
                                                }
                                            }
                                        }

                                        MapPart.Page -> {
                                            // The place sheet at the bottom edge, the credits and the buttons riding on it
                                            // (gone while the sheet takes the whole screen), up to under the search bar.
                                            (page.takeIf { staying } ?: kept.page)?.sheet?.invoke(
                                                SheetFrame(
                                                    topSpace = underSafeTop + barHeight + Space.sm,
                                                    bottomInset = barInsets.calculateBottomPadding(),
                                                    sheetModifier = (if (staying) reportsSheetTop else Modifier).then(underStartSearch),
                                                    above = { Box(underStartSearch) { riding(false) } },
                                                    ride = ride,
                                                    // The sheet's own host, always laid out when no modal panel covers it: a write's Undo or its failure shows at every stop.
                                                    snackbars = { sheetSnackbars(staying) },
                                                    snackbarSpace = insets.calculateBottomPadding() + Space.sm,
                                                    onMapBottom = { bottom ->
                                                        // Not from a sheet that is leaving: the map's room is the
                                                        // whole map again, and its last layout must not say otherwise.
                                                        if (staying) {
                                                            // Nor while the sheet fades out under a route that starts guiding.
                                                            if (guidance == null) report(DpRect(0.dp, roomTop, screenWidth, bottom))
                                                            // A track's sheet covers the map up to there, with the controls on it.
                                                            if (trackSheet) reportCover(screenHeight - bottom)
                                                        }
                                                    },
                                                    // In the place of the results it was picked from, it is there at once.
                                                    opensAtOnce = kept.sheets.before == MapPart.Results,
                                                ),
                                            )
                                        }

                                        MapPart.None -> {}
                                    }
                                }
                            }
                            // Typing on a phone: the bar grown into a page over the map.
                            AnimatedVisibility(visible = searchPage, enter = EnterTransition.None, exit = ExitTransition.None) {
                                val staying = transition.targetState == EnterExitState.Visible
                                InPart(shared, this) {
                                    (search.takeIf { staying } ?: kept.searchPage)?.let { shownSearch ->
                                        SearchPage(
                                            shownSearch,
                                            Modifier.fillMaxSize().sharedBoundsOf(SEARCH_BAR_BOUNDS, pillShape(SearchBarHeight)),
                                            hint = searchHint,
                                            // Leaving, it gives the focus up to the bar it shrinks into.
                                            takesFocus = staying,
                                            reach = searchReach,
                                            snackbars = {
                                                if (staying && snackbarOwner == SnackbarOwner.SearchPage) {
                                                    PanelSnackbars(snackbarHostState)
                                                }
                                            },
                                        )
                                    }
                                }
                            }
                        }
                        // Over route planning, as Google Maps' start field opens its own search.
                        StartSearchOverlay(
                            startSearch,
                            wide,
                            panelWidth,
                            searchReach,
                            snackbars = { if (snackbarOwner == SnackbarOwner.StartSearch) PanelSnackbars(snackbarHostState) },
                        )
                    }
                    // Over everything else: the offline sheet over a shade, Layers without one (both opened over
                    // the map, a peeking or half sheet, or beside a wide screen's panel).
                    if (regions != null) {
                        if (offlineShown) SystemBack { offlineOpen = false }
                        OfflinePanel(
                            visible = offlineShown,
                            // Offline maps opens over the map: the sheet goes.
                            ui =
                                regions.copy(
                                    onOpenOfflineMaps = {
                                        offlineOpen = false
                                        regions.onOpenOfflineMaps()
                                    },
                                ),
                            onClose = { offlineOpen = false },
                            snackbars = { if (snackbarOwner == SnackbarOwner.Offline) PanelSnackbars(snackbarHostState) },
                        )
                    }
                    if (layers != null) {
                        if (layersShown) SystemBack { layersOpen = false }
                        MapLayersPanel(
                            visible = layersShown,
                            ui =
                                layers.copy(
                                    onOpenTheme = { opened ->
                                        layersOpen = false
                                        layers.onOpenTheme(opened)
                                    },
                                    // A layer of the normal map toggled in a theme closes the theme, so the map shows it at once.
                                    onDetailChange = { detail, on ->
                                        theme?.onClose?.invoke()
                                        layers.onDetailChange(detail, on)
                                    },
                                ),
                            onClose = { layersOpen = false },
                            snackbars = { if (snackbarOwner == SnackbarOwner.Layers) PanelSnackbars(snackbarHostState) },
                        )
                    }
                    if (!closePanels) {
                        placePage?.composer?.invoke {
                            if (snackbarOwner == SnackbarOwner.Composer) PanelSnackbars(snackbarHostState)
                        }
                    }
                }
                // The room a page left in view is not the guidance or planned along-route screen's.
                if (guidance != null || plannedAlongShown) SideEffect { report(null) }
            }
            // Over the map alone: the banner and the bar slide in when a route starts guiding, and out when it ends.
            if (!pickingMode) {
                // Under the banner, the one notice guidance has: what is missing (a route that fails says so in the banner).
                val guidanceNotice =
                    guidanceNotice(offline, chipParts, dismissedParts, guidance?.positionTrouble, guidance?.onFixPosition != null)
                GuidanceOverlay(
                    guidance,
                    attribution,
                    snackbarHostState,
                    onOpenMapData = openMapData,
                    snackbars = snackbarOwner == SnackbarOwner.Guidance,
                ) {
                    NoticePlace(guidanceNotice, noticeActions, gapAbove = Space.sm)
                }
                PlannedAlongRouteOverlay(
                    searchUi = if (guidance == null) plannedAlongSearch else null,
                    attribution = attribution,
                    snackbarHostState = snackbarHostState,
                    onOpenMapData = openMapData,
                    buttons = {
                        MapButtonStack(
                            buttons = buttons.copy(layers = null),
                            riding = true,
                        )
                    },
                    snackbars = snackbarOwner == SnackbarOwner.PlannedAlong,
                )
            }
        }
        if (missingOpen) SystemBack { missingOpen = false }
        // A panel open over the pin takes Back first, whichever opened last; the pick ends with the next Back.
        val panelOverPick = layersShown || offlineShown || missingOpen || mapDataOpen || foragingOpen || emissionZone != null
        if (spotPicking && !panelOverPick) SystemBack { addSpot.onBack() }
        MissingServicesPanel(
            visible = missingOpen,
            parts = chipParts,
            retrying = retrying,
            onTryAgain = onTryAgain,
            onClose = { missingOpen = false },
            busy = busyServices,
            pinakesFallback = pinakesFallback,
            snackbars = { if (snackbarOwner == SnackbarOwner.MissingServices) PanelSnackbars(snackbarHostState) },
        )
        if (mapDataOpen) SystemBack { mapDataOpen = false }
        MapDataPanel(
            visible = mapDataOpen,
            ui = dataUi,
            onClose = { mapDataOpen = false },
            snackbars = { if (snackbarOwner == SnackbarOwner.MapData) PanelSnackbars(snackbarHostState) },
        )
        if (foragingOpen) SystemBack { onCloseForagingCell() }
        // With a theme open its own sheet shows the tapped cell, forest or find: never this modal over it.
        ForagingForecastPanel(
            forecast = foragingCell.takeIf { theme == null },
            onClose = onCloseForagingCell,
            forest = foragingForest.takeIf { theme == null },
            forestSummary = foragingForestSummary,
            findCell = foragingFind.takeIf { theme == null },
            cellFinds = foragingCellFinds,
            findsUnreachable = foragingFindsUnreachable,
            onRetryFinds = onRetryForagingFinds,
            onShareFind = onShareForagingFind,
            onOpenForestPlace = onOpenForagingPlace,
            region = foragingRegion,
            mushroomPickingBans = mushroomPickingBans,
            onOpenMushroomPickingBans = onOpenMushroomPickingBans,
            now = foragingNow,
            credits = foragingCredits,
            snackbars = { if (snackbarOwner == SnackbarOwner.Foraging) PanelSnackbars(snackbarHostState) },
        )
        if (emissionZone != null) {
            val openLink = rememberSafeLinkOpener()
            val routeOptions = LocalRouteOptions.current
            SystemBack { onCloseEmissionZone() }
            EmissionZoneDetailDialog(
                warning =
                    RouteEmissionZoneWarning(
                        severity = emissionZone.detail.severity,
                        line = emissionZone.zone.name,
                        details = listOf(emissionZone.detail),
                        needsEmissionClassAction = emissionZone.detail.needsEmissionClassAction,
                    ),
                onOpenUrl = openLink,
                onOpenMyVehicle =
                    routeOptions?.onOpenMyVehicle?.let { open ->
                        {
                            onCloseEmissionZone()
                            open()
                        }
                    },
                onDismiss = onCloseEmissionZone,
                showCrossing = false,
            )
        }
    }
}

/** Which surface currently owns the map screen's single [SnackbarHost], ordered top to bottom. */
private enum class SnackbarOwner {
    Foraging,
    MapData,
    MissingServices,
    Picker,
    Guidance,
    PlannedAlong,
    StartSearch,
    SearchPage,
    Composer,
    Layers,
    Offline,
    Map,
}

/** The map's snackbars over an open panel: clear of a side navigation bar or cutout, as BottomControls' host is; the panel pads the bottom. */
@Composable
private fun PanelSnackbars(snackbarHostState: SnackbarHostState) {
    SnackbarHost(
        snackbarHostState,
        Modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .padding(horizontal = MapControlMargin)
            .padding(bottom = MapControlMargin),
    )
}

internal fun settingsLabel(updateReady: Boolean) = if (updateReady) "Settings, update ready" else "Settings"

internal fun youLabel(updateReady: Boolean) = if (updateReady) "You, update ready" else "You"

private val BarAvatarSize = 32.dp

/** You entry at the bar's end (avatar when signed in, person icon when signed out), with the update dot while [updateReady]. */
@Composable
private fun YouInBar(
    user: AccountUser?,
    updateReady: Boolean,
    onOpenYou: () -> Unit,
) {
    Box {
        IconButton(
            onClick = onOpenYou,
            modifier = Modifier.semantics { contentDescription = youLabel(updateReady) },
        ) {
            if (user != null) {
                ProfileAvatar(user = user, size = BarAvatarSize)
            } else {
                Icon(
                    AppIcons.AccountCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (updateReady) UpdateDot(Modifier.align(Alignment.TopEnd).padding(top = Space.xs, end = Space.xs))
    }
}

/** Floating circular You button when search is unavailable and a user is signed in. */
@Composable
private fun YouMapButton(
    user: AccountUser,
    updateReady: Boolean,
    onClick: () -> Unit,
) {
    Box(Modifier.size(TopControlSize)) {
        Surface(
            onClick = onClick,
            modifier = Modifier.fillMaxSize().semantics { contentDescription = youLabel(updateReady) },
            shape = CircleShape,
            color = MapSurfaces.control,
            border = MapSurfaces.edge,
            shadowElevation = Elevation.raised,
        ) {
            Box(contentAlignment = Alignment.Center) {
                ProfileAvatar(user = user, size = BarAvatarSize)
            }
        }
        if (updateReady) UpdateDot(Modifier.align(Alignment.TopEnd))
    }
}

/**
 * The 10 dp update dot, ringed in [ringColor] so it stands out on any map or top bar; Material's
 * 6 dp badge dot was hard to see. The words say it to TalkBack.
 */
@Composable
internal fun UpdateDot(
    modifier: Modifier = Modifier,
    ringColor: Color = MapSurfaces.control,
) {
    Box(
        modifier
            .size(14.dp)
            .border(2.dp, ringColor, CircleShape)
            .padding(2.dp)
            .background(MaterialTheme.colorScheme.error, CircleShape),
    )
}

/** Tells [onTop] where this element's top edge is in the root's pixels; out of TalkBack's reach while [covered] by a sheet. */
private fun Modifier.underSheet(
    covered: Boolean,
    onTop: (Float) -> Unit,
): Modifier = onGloballyPositioned { onTop(it.positionInRoot().y) }.then(if (covered) Modifier.clearAndSetSemantics {} else Modifier)

/**
 * Lays this out [start] and [end] wider than its parent allows on those sides: a row that scrolls
 * sideways reaches the screen's edges past the map controls' margin, while its content padding keeps
 * its first and last items inside that margin when it does not scroll.
 */
private fun Modifier.toScreenEdges(
    start: Dp,
    end: Dp,
): Modifier =
    layout { measurable, constraints ->
        // Without a bounded width there is no edge to reach.
        val before = if (constraints.hasBoundedWidth) start.roundToPx() else 0
        val after = if (constraints.hasBoundedWidth) end.roundToPx() else 0
        val placeable =
            measurable.measure(constraints.copy(maxWidth = constraints.maxWidth + before + after))
        val width = (placeable.width - before - after).coerceAtLeast(constraints.minWidth)
        // Relative: in a right-to-left layout the start side is the right one.
        layout(width, placeable.height) { placeable.placeRelative(-before, 0) }
    }

/**
 * Where the map left in view starts, under a safe area of [safeTop]: under the search bar (the route
 * panel in its place, [barHeight] high), or under the notices below it when they are [bannersHeight] tall. Across the room's whole width, though the
 * notices are narrower on a wide screen: simpler than cutting out their shape, and it costs at most
 * their height.
 */
internal fun uncoveredMapTop(
    safeTop: Dp,
    bannersHeight: Dp,
    barHeight: Dp = SearchBarHeight,
): Dp {
    val underBar = safeTop + MapControlMargin + barHeight + Space.sm
    return if (bannersHeight > 0.dp) underBar + bannersHeight + Space.sm else underBar
}

/**
 * The map beside the place panel of a wide screen of [width] x [height]: from [top], past the
 * panel's side, above my location and the credits, inside the safe area.
 */
@Composable
private fun panelUncoveredMap(
    width: Dp,
    height: Dp,
    top: Dp,
    panelWidth: Dp,
    direction: LayoutDirection,
): DpRect {
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val left = insets.calculateLeftPadding(direction)
    val right = width - insets.calculateRightPadding(direction)
    val panelEdge = MapControlMargin + panelWidth
    return DpRect(
        left = if (direction == LayoutDirection.Ltr) left + panelEdge else left,
        top = top,
        right = if (direction == LayoutDirection.Ltr) right else right - panelEdge,
        bottom = height - insets.calculateBottomPadding() - MapControlMargin - BottomControlsHeight,
    )
}

/** The round buttons as the screen shows them now: whether the map is [turned], with the live map's [controls]. */
private data class MapButtons(
    val turned: Boolean,
    val controls: MapControlsUi,
    val zoomShown: Boolean,
    val onMyLocation: () -> Unit,
    val layers: MapLayersUi?,
    val onOpenLayers: () -> Unit,
    /** The Overnight view's Add a spot; null where it is not offered. */
    val onAddSpot: (() -> Unit)? = null,
)

/**
 * The map's bottom line: the credits chip in the bottom start corner, with the scale bar over it,
 * and the column of round buttons at the end, from the top the compass (while the map is turned),
 * the zoom buttons, Layers and My location, [MapButtonGap] apart; snackbars above both. Riding on a
 * sheet, [ride] says how far they are faded: under half they take no tap.
 */
@Composable
private fun BottomControls(
    credits: List<AttributionLink>,
    onOpenMapData: () -> Unit,
    buttons: MapButtons,
    snackbarHostState: SnackbarHostState,
    creditsStart: Dp = 0.dp,
    snackbarStart: Dp = 0.dp,
    /** False where the screen shows its snackbars elsewhere (the place sheet and the panels have their own host). */
    snackbars: Boolean = true,
    ride: RideFade? = null,
    imageryNote: String? = null,
) {
    val riding by remember(ride) { derivedStateOf { ride == null || ride.alpha >= 0.5f } }
    Column(Modifier.fillMaxWidth().then(if (riding) Modifier else Modifier.clearAndSetSemantics {})) {
        if (snackbars) {
            Box(
                Modifier
                    .fillMaxWidth()
                    .padding(start = snackbarStart)
                    .padding(bottom = MapButtonGap),
                contentAlignment = Alignment.Center,
            ) {
                SnackbarHost(hostState = snackbarHostState)
            }
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f).padding(start = creditsStart)) {
                buttons.controls.scaleBar?.let { scaleBar -> Box(Modifier.padding(bottom = Space.sm)) { scaleBar() } }
                var shownNote by remember { mutableStateOf(imageryNote) }
                if (imageryNote != null) shownNote = imageryNote
                AnimatedVisibility(
                    visible = imageryNote != null,
                    enter = fadeIn(Motion.effects()),
                    exit = fadeOut(Motion.effectsFast()),
                ) {
                    shownNote?.let { note ->
                        ImageryNotePill(note, Modifier.padding(bottom = Space.xs))
                    }
                }
                CreditsChip(credits, onClick = onOpenMapData, enabled = riding)
            }
            Spacer(Modifier.width(MapButtonGap))
            MapButtonStack(buttons = buttons, riding = riding)
        }
    }
}

@Composable
private fun MapButtonStack(
    buttons: MapButtons,
    riding: Boolean,
) {
    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(MapButtonGap)) {
        AnimatedVisibility(buttons.turned, enter = fadeIn(Motion.effects()), exit = fadeOut(Motion.effects())) {
            Compass(buttons.controls.bearing, buttons.controls.onNorthUp, enabled = riding)
        }
        if (buttons.zoomShown) {
            ZoomButtons(buttons.controls.onZoomIn, buttons.controls.onZoomOut, enabled = riding)
        }
        buttons.onAddSpot?.let { onAddSpot ->
            MapButton(
                icon = AppIcons.AddLocation,
                contentDescription = "Add a spot",
                onClick = onAddSpot,
                enabled = riding,
            )
        }
        buttons.layers?.let { layers ->
            // Tinted while the map is not as it starts (another map type, a layer that is off by
            // default switched on), as the voice switch is while it speaks; TalkBack names them.
            val changed = layers.choice.changedFromDefault
            MapButton(
                icon = AppIcons.Layers,
                contentDescription = "Map layers",
                onClick = buttons.onOpenLayers,
                tinted = changed != null,
                stateDescription = changed,
                enabled = riding,
            )
        }
        val following = buttons.controls.following
        MapButton(
            icon = if (following) AppIcons.MyLocationFollowing else AppIcons.MyLocation,
            contentDescription = "Show my location",
            onClick = buttons.onMyLocation,
            tinted = true,
            stateDescription = if (following) "Following" else null,
            enabled = riding,
        )
    }
}

/** The pin of Add a spot, as big as a picked result's pin. */
private val SpotPinSize = DpSize(30.dp, 37.dp)

/** The bar in the search bar's place while something is picked on the map: Back and what to do. */
@Composable
private fun PickPromptBar(
    title: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth().heightIn(min = SearchBarHeight),
        shape = pillShape(SearchBarHeight),
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Row(
            Modifier.heightIn(min = SearchBarHeight).padding(end = Space.lg),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = onBack) {
                Icon(AppIcons.ArrowBack, contentDescription = "Back")
            }
            Text(title, style = MaterialTheme.typography.bodyLarge)
        }
    }
}

/** Under the pin of Add a spot, in the Overnight card's place: the one button that takes the point. */
@Composable
private fun PickSpotBar(
    onPick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Button(
            onClick = onPick,
            modifier = Modifier.fillMaxWidth().padding(Space.md).heightIn(min = TouchTarget),
        ) {
            Text(PICK_THIS_SPOT)
        }
    }
}

/** A soft shade under the status bar, so its icons stay readable over any map. */
@Composable
internal fun StatusBarScrim() {
    val top = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val shade = MaterialTheme.colorScheme.surface
    Box(
        Modifier
            .fillMaxWidth()
            .height(top + MapControlMargin)
            .background(Brush.verticalGradient(listOf(shade.copy(alpha = 0.7f), shade.copy(alpha = 0f)))),
    )
}

/**
 * Typing on a phone: the search bar grown into a page over the map, in the bar's own fill, with the
 * field where the bar was (saying [hint] while empty) and the list under it: the grid of kinds of
 * place, Events, Bookmarks and the recent searches, then the results as they come.
 */
@Composable
private fun SearchPage(
    search: MapSearch,
    modifier: Modifier = Modifier.fillMaxSize(),
    hint: String = SEARCH_HINT,
    takesFocus: Boolean = true,
    reach: SearchReach = SearchReach.Online,
    snackbars: @Composable () -> Unit = {},
) {
    Surface(modifier.semantics { paneTitle = SEARCH_PAGE }, color = MapSurfaces.control) {
        Box(Modifier.fillMaxSize()) {
            Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
                SearchBar(
                    state = search.state,
                    actions = search.actions,
                    container = false,
                    modifier = Modifier.padding(MapControlMargin),
                    hint = hint,
                    takesFocus = takesFocus,
                )
                SearchList(
                    search.state,
                    search.recents,
                    search.userLocation,
                    search.actions,
                    modifier = Modifier.weight(1f).imePadding(),
                    credits = search.credits,
                    now = search.now,
                    reach = reach,
                )
            }
            Box(
                Modifier
                    .align(Alignment.BottomCenter)
                    .windowInsetsPadding(WindowInsets.ime.union(WindowInsets.navigationBars).only(WindowInsetsSides.Bottom)),
            ) { snackbars() }
        }
    }
}

/** What TalkBack calls the search page and the search panel of a wide screen when they open. */
internal const val SEARCH_PAGE = "Search"

/**
 * Search in the side panel of a wide screen, under the bar: where search starts, then the results.
 * It floats over the map like the bar above it, with the same edge in dark ([MapSurfaces]); the
 * credits chip beside it names the results' sources in Map data.
 */
@Composable
private fun SearchPanel(
    search: MapSearch,
    modifier: Modifier = Modifier,
    reach: SearchReach = SearchReach.Online,
) {
    Surface(
        modifier = modifier.semantics { paneTitle = if (search.state.mode == SearchMode.Results) SEARCH_RESULTS else SEARCH_PAGE },
        shape = MaterialTheme.shapes.extraLarge,
        color = MapSurfaces.sheet,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        SearchList(
            search.state,
            search.recents,
            search.userLocation,
            search.actions,
            contentPadding = PaddingValues(vertical = Space.sm),
            now = search.now,
            rowsGrow = true,
            reach = reach,
        )
    }
}

/** What a phone's sheet or a wide screen's panel shows. */
internal enum class MapPart { None, Results, Page }

/** The part shown now and the one it took the place of. Plain fields: seen while composing, they write no state. */
internal class PartHistory {
    var current = MapPart.None
        private set

    /** The part that showed before [current]. */
    var before = MapPart.None
        private set

    fun see(part: MapPart) {
        if (part == current) return
        before = current
        current = part
    }
}

/**
 * What each part of the map screen showed while it was the one on screen: a part that leaves fades
 * out with that, though its state has moved on by then (a closed search is an empty one, a closed
 * place is none). A part that stays reads its state itself, so it never shows a kept copy. Plain
 * fields: written while composing, they write no state.
 */
private class KeptParts {
    /** Search as the bar on the map last showed it, and as the phone's search page did. */
    var bar: MapSearch? = null
    var searchPage: MapSearch? = null

    /** Search as the phone's results sheet last showed it, and as the wide screen's panel did. */
    var results: MapSearch? = null
    var panel: MapSearch? = null
    var page: PlacePageSlot? = null
    val sheets = PartHistory()
}

/** [content] as a part of the map screen that comes and goes: what is in it can share its bounds ([LocalTransitionScopes]). */
@Composable
private fun InPart(
    shared: SharedTransitionScope,
    visibility: AnimatedVisibilityScope,
    content: @Composable () -> Unit,
) {
    val scopes = remember(shared, visibility) { TransitionScopes(shared, visibility) }
    CompositionLocalProvider(LocalTransitionScopes provides scopes, content = content)
}

/**
 * A round button over the map, 48 dp, its icon in `primary` when [tinted], the whole button when [filled].
 * While not [enabled] (faded on a sheet that rises) it takes no tap.
 */
@Composable
internal fun MapButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tinted: Boolean = false,
    filled: Boolean = false,
    badge: Boolean = false,
    /** What TalkBack says of the button's state after its name; null for none. */
    stateDescription: String? = null,
    enabled: Boolean = true,
) {
    Box(modifier.size(TopControlSize)) {
        Surface(
            onClick = onClick,
            enabled = enabled,
            modifier = Modifier.fillMaxSize().semantics { stateDescription?.let { this.stateDescription = it } },
            shape = CircleShape,
            color = if (filled) MaterialTheme.colorScheme.primary else MapSurfaces.control,
            border = MapSurfaces.edge.takeUnless { filled },
            contentColor =
                when {
                    filled -> MaterialTheme.colorScheme.onPrimary
                    tinted -> MaterialTheme.colorScheme.primary
                    else -> MaterialTheme.colorScheme.onSurfaceVariant
                },
            shadowElevation = Elevation.raised,
        ) {
            Box(contentAlignment = Alignment.Center) {
                // A changed icon (My location following) cross-fades and grows in from 0.8.
                AnimatedContent(
                    icon,
                    transitionSpec = {
                        (scaleIn(Motion.spatialFast(), initialScale = 0.8f) + fadeIn(Motion.spatialFast())) togetherWith
                            fadeOut(Motion.spatialFast())
                    },
                    label = "icon",
                ) { shownIcon -> Icon(shownIcon, contentDescription = contentDescription) }
            }
        }
        if (badge) UpdateDot(Modifier.align(Alignment.TopEnd))
    }
}

/**
 * The compass: a needle that points north on a round button, while the map is turned or tilted; a
 * tap turns the map north up and flat. [bearing] is read only where the needle is drawn, so a turn
 * of the map redraws the needle and recomposes nothing.
 */
@Composable
private fun Compass(
    bearing: () -> Float,
    onNorthUp: () -> Unit,
    enabled: Boolean = true,
) {
    val north = MaterialTheme.colorScheme.error
    val south = MaterialTheme.colorScheme.onSurfaceVariant
    Surface(
        onClick = onNorthUp,
        enabled = enabled,
        modifier = Modifier.size(TopControlSize).semantics { contentDescription = "Compass, turn north up" },
        shape = CircleShape,
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Canvas(Modifier.padding(Space.md).fillMaxSize().graphicsLayer { rotationZ = -bearing() }) {
            val mid = size.width / 2
            val half = size.width / 5
            drawPath(
                Path().apply {
                    moveTo(mid, 0f)
                    lineTo(mid + half, size.height / 2)
                    lineTo(mid - half, size.height / 2)
                    close()
                },
                north,
            )
            drawPath(
                Path().apply {
                    moveTo(mid, size.height)
                    lineTo(mid + half, size.height / 2)
                    lineTo(mid - half, size.height / 2)
                    close()
                },
                south,
            )
        }
    }
}

/** Zoom in over zoom out, one 48 x 96 pill, as Settings → Zoom buttons and an assistive service show them. */
@Composable
private fun ZoomButtons(
    onZoomIn: () -> Unit,
    onZoomOut: () -> Unit,
    enabled: Boolean = true,
) {
    Surface(
        modifier = Modifier.width(TopControlSize),
        shape = pillShape(TopControlSize),
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        contentColor = MaterialTheme.colorScheme.onSurfaceVariant,
        shadowElevation = Elevation.raised,
    ) {
        Column {
            IconButton(onClick = onZoomIn, enabled = enabled) { Icon(AppIcons.Add, contentDescription = "Zoom in") }
            IconButton(onClick = onZoomOut, enabled = enabled) { Icon(AppIcons.Remove, contentDescription = "Zoom out") }
        }
    }
}

/**
 * The stop the phone results sheet rests at for [state] ([ResultsSheet]'s `rest`): its lowest while
 * the list holds only the line on why nothing is listed (and the chips over it), so the map stays in
 * view (a kind of place's marks are the answer there); half once there are results; null while a
 * search with nothing listed yet still runs, or a kind of place's list may still get the places the
 * map marks ([SearchState.marksRead]), so the sheet does not go one way only to come back.
 */
internal fun resultsSheetRest(
    state: SearchState,
    recents: List<RecentSearch>,
): SheetStop? =
    when {
        recentsFor(state, recents) != null -> SheetStop.Half

        state.listed.isNotEmpty() -> SheetStop.Half

        state.searching ||
            (
                state.categoryOnMap != null &&
                    !state.marksRead &&
                    state.scope != SearchScope.Everywhere &&
                    !state.mapMovedSinceAsked
            ) -> null

        statusLine(state) != null -> SheetStop.Lowest

        else -> null
    }
