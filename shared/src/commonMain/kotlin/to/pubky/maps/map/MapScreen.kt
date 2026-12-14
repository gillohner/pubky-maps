package to.pubky.maps.map

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.Stable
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
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.links.GeoPoint
import to.pubky.maps.offline.regions.RegionNotice
import to.pubky.maps.place.PlaceClock
import to.pubky.maps.routing.GuidanceBanner
import to.pubky.maps.routing.GuidanceBar
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.search.RecentSearch
import to.pubky.maps.search.SEARCH_HINT
import to.pubky.maps.search.SEARCH_OFFLINE_HINT
import to.pubky.maps.search.SearchActions
import to.pubky.maps.search.SearchBar
import to.pubky.maps.search.SearchBarHeight
import to.pubky.maps.search.SearchDivider
import to.pubky.maps.search.SearchList
import to.pubky.maps.search.SearchMode
import to.pubky.maps.search.SearchState
import to.pubky.maps.search.SearchThisAreaButton
import to.pubky.maps.search.categoryOnMap
import to.pubky.maps.search.recentsFor
import to.pubky.maps.search.statusLine
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.SystemBack
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.reducedMotion
import to.pubky.maps.ui.rememberAssistiveService

/** Space between the screen's safe area and the map controls. */
internal val MapControlMargin = Space.lg

/** Size of the round buttons on the map, and of the area picker's bar. */
internal val TopControlSize = TouchTarget

/** Between the round buttons, and between the controls riding on a sheet and its top edge. */
internal val MapButtonGap = Space.md

/** From this width on, search shows beside the map in a side panel (tablets, phones in landscape). */
internal val SidePanelMinWidth = 600.dp

/** Width of the search bar and its panel beside the map. */
internal val SidePanelWidth = 400.dp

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
 * The place page in the map screen: [sheet] at the bottom of a phone (given its largest height and the
 * system bar inset under it), [panel] beside the map on a wide screen. [full] is true while the phone
 * sheet takes the whole screen.
 */
class PlacePageSlot(
    val full: Boolean,
    val sheet: @Composable (maxHeight: Dp, bottomInset: Dp) -> Unit,
    val panel: @Composable (modifier: Modifier) -> Unit,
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
)

/**
 * The search for the start of directions ([to.pubky.maps.routing.DirectionsUi.onChooseStart]), with
 * the words its empty bar says ("Choose start").
 */
data class StartSearch(
    val search: MapSearch,
    val hint: String,
)

/**
 * The map screen: [map] fills the screen, the controls sit on top of it inside the safe area. The
 * search bar top start with Settings beside it (with a dot while [updateReady]), my location bottom
 * end with the data credits under it in the bottom start corner, and [placeCard] (a place opened
 * from a link or picked in search) under them at the bottom. A soft scrim under the status bar
 * keeps its icons readable. [missing] parts of the app (a service whose every server failed) show
 * in a line under the bar, wrapped when they do not fit. Search: typing opens a full-screen page on
 * a phone and a panel beside the map on a wide screen; results show as pins and in a list (a sheet
 * at the bottom on a phone, the panel on a wide screen). [search] is null where search is not
 * available. While [areaPicker] is set, the map shows only the area picker over it. While a place
 * page shows, [onUncoveredMap] is given the part of the map it leaves in view (under the search bar
 * and the notices under it, above the sheet and the controls riding on it, or beside the panel and
 * above the credits), in the map's dp; null while none shows. [onSheetAtTop] is told whether the
 * phone sheet is at its top stop. While [placeCard] shows, [onCardCover] is given how high the card and
 * the controls over it (my location, the credits) cover the map from its bottom edge, as they are laid
 * out at the font size the phone uses; null while no card shows.
 */
@Composable
fun MapScreen(
    attribution: List<AttributionLink>,
    mapUnavailable: Boolean,
    onRetryMap: () -> Unit,
    onMyLocation: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier,
    updateReady: Boolean = false,
    missing: Set<ServicePart> = emptySet(),
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    placeCard: (@Composable () -> Unit)? = null,
    search: MapSearch? = null,
    placePage: PlacePageSlot? = null,
    areaPicker: AreaPickerUi? = null,
    onUncoveredMap: (DpRect?) -> Unit = {},
    onSheetAtTop: (Boolean) -> Unit = {},
    onCardCover: (Dp?) -> Unit = {},
    /** A route guiding the user: the map shows only its banner and bar, no search or place page. */
    guidance: GuidanceUi? = null,
    /** The layers the map can draw; null shows no Layers button. */
    layers: MapLayersUi? = null,
    /** The search for the start of the place page's directions, open over the page; null while closed. */
    startSearch: StartSearch? = null,
    /** The credits of what the map shows, for the Map data panel; null: the map style's [attribution] alone. */
    mapData: MapDataUi? = null,
    controls: MapControlsUi = MapControlsUi(),
    /** Whether the user moves the map and whether it is alone on the screen, shared with the live map. */
    chrome: MapChromeState = rememberMapChromeState(),
    /** Offline mode and the downloaded regions; null where there are none. */
    regions: MapRegionsUi? = null,
    map: @Composable () -> Unit,
) {
    // Kept on rotation, as Google Maps keeps its Layers sheet open; closed when guidance, the area
    // picker or a phone's sheet or search page takes the map (a rotation to portrait beside a place or
    // the search, a link opening a place), so it does not come back over the map after them and the
    // map's messages have one host.
    var layersOpen by rememberSaveable { mutableStateOf(false) }
    // The Map data panel, opened from the credits chip: over everything, the area picker and guidance too.
    var mapDataOpen by rememberSaveable { mutableStateOf(false) }
    // The offline icon's sheet; closed, like the layers, when something else takes the map.
    var offlineOpen by rememberSaveable { mutableStateOf(false) }
    val mapTaken = guidance != null || areaPicker != null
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
    // The sheet says why the map is offline: once it is not (Offline mode turned off while online,
    // or the connection back), the sheet goes with the icon that opened it.
    LaunchedEffect(offline) { if (!offline) offlineOpen = false }
    val rules = chromeRules(rememberAssistiveService(), reducedMotion(), guidance = guidance != null)
    val faded = rememberFaded(chrome, rules)
    val shown = chromeShown(chrome.mapAlone, faded, chrome.turned)
    val zoomShown = zoomButtonsShown(controls.zoomButtons, rememberAssistiveService())
    val dataUi = mapData ?: MapDataUi(attribution)
    val openMapData = { mapDataOpen = true }
    // The screen as laid out, to measure from its bottom edge how high the place card covers the map.
    val screen = remember { Placed() }
    BoxWithConstraints(modifier.fillMaxSize().onPlaced { screen.coordinates = it }) {
        val wide = maxWidth >= SidePanelMinWidth
        val mode = search?.state?.mode ?: SearchMode.Idle
        val sheetShown = search != null && !wide && mode == SearchMode.Results && placeCard == null && placePage == null
        val pageSheet = placePage != null && !wide
        val pagePanel = placePage != null && wide
        val screenHeight = maxHeight
        val screenWidth = maxWidth
        val report by rememberUpdatedState(onUncoveredMap)
        // A tap on the empty map takes the controls away only while nothing is open on it; anything
        // that opens brings them back, as Back does.
        val tapMayHide =
            rules.tapHides && mode == SearchMode.Idle && placeCard == null && placePage == null && !mapTaken &&
                startSearch == null && !layersOpen && !mapDataOpen && !offlineOpen
        SideEffect { chrome.tapMayHide = tapMayHide }
        LaunchedEffect(tapMayHide) { if (!tapMayHide) chrome.showControls() }
        SystemBack(enabled = chrome.mapAlone) { chrome.showControls() }
        // The map unavailable notice and the degraded banner under the bar cover the map: the room
        // starts under them (they are 0 dp tall when none shows).
        var bannersHeight by remember { mutableStateOf(0.dp) }
        val density = LocalDensity.current
        val roomTop = uncoveredMapTop(WindowInsets.safeDrawing.asPaddingValues().calculateTopPadding(), bannersHeight)
        // The phone sheet's room is known only once the sheet is placed (it reports it then).
        val panelRoom =
            if (pagePanel && areaPicker == null) panelUncoveredMap(maxWidth, maxHeight, roomTop, LocalLayoutDirection.current) else null
        if (!pageSheet || areaPicker != null) SideEffect { report(panelRoom) }
        val sheetAtTop = pageSheet && areaPicker == null && placePage.full
        // A phone's results or place sheet raised over a notice under the search bar or the "Search this
        // area" pill covers it: TalkBack skips each one while the sheet's top edge is at or above its own
        // (the sheet runs to the bottom, so it covers it whole). Compose's own check of covered nodes
        // counts only the sheet's handle and rows, not the empty part under a short list. By the edges,
        // not the stop: a short place page's top stop ends low on the screen, under the notices. In the
        // root's pixels; the sheet's is infinite while no sheet is there.
        var sheetTop by remember { mutableFloatStateOf(Float.POSITIVE_INFINITY) }
        var unavailableTop by remember { mutableFloatStateOf(0f) }
        var bannerTop by remember { mutableFloatStateOf(0f) }
        var chipTop by remember { mutableFloatStateOf(0f) }
        var pillTop by remember { mutableFloatStateOf(0f) }
        val unavailableCovered by remember { derivedStateOf { sheetTop.isFinite() && sheetTop <= unavailableTop } }
        val bannerCovered by remember { derivedStateOf { sheetTop.isFinite() && sheetTop <= bannerTop } }
        val chipCovered by remember { derivedStateOf { sheetTop.isFinite() && sheetTop <= chipTop } }
        val pillCovered by remember { derivedStateOf { sheetTop.isFinite() && sheetTop <= pillTop } }
        val reportsSheetTop = Modifier.onGloballyPositioned { sheetTop = it.positionInRoot().y }
        if (sheetShown || pageSheet) DisposableEffect(pageSheet) { onDispose { sheetTop = Float.POSITIVE_INFINITY } }
        val reportAtTop by rememberUpdatedState(onSheetAtTop)
        SideEffect { reportAtTop(sheetAtTop) }
        // The card with the controls over it shows in the bottom column below (its height is reported
        // once my location is placed over it); elsewhere nothing covers the map as a card does.
        val reportCover by rememberUpdatedState(onCardCover)
        val cardShown = placeCard != null && !sheetShown && !pageSheet && areaPicker == null && guidance == null
        if (!cardShown) SideEffect { reportCover(null) }
        map()
        val buttons =
            MapButtons(
                shown = shown,
                controls = controls,
                zoomShown = zoomShown,
                onMyLocation = onMyLocation,
                layers = layers,
                onOpenLayers = { layersOpen = true },
            )
        // On a sheet the column rides without Layers: its panel does not open over a sheet.
        val ridingButtons = MapButtons(shown, controls, zoomShown, onMyLocation, layers = null, onOpenLayers = {})
        // Under the open Map data panel nothing else is in TalkBack's reach, as under a modal sheet.
        Box(Modifier.fillMaxSize().then(if (mapDataOpen) Modifier.clearAndSetSemantics {} else Modifier)) {
            if (areaPicker != null) {
                AreaPickerOverlay(areaPicker, attribution, onOpenMapData = openMapData)
            } else if (guidance != null) {
                SideEffect { report(null) }
                GuidanceOverlay(guidance, attribution, missing, snackbarHostState, onOpenMapData = openMapData)
            } else {
                StatusBarScrim()
                val searchPage = search != null && !wide && mode == SearchMode.Editing
                val sheetTakesMap = sheetShown || pageSheet || searchPage
                LaunchedEffect(sheetTakesMap) {
                    if (sheetTakesMap) {
                        layersOpen = false
                        offlineOpen = false
                    }
                }
                val layersShown = layers != null && layersOpen && !sheetTakesMap
                val offlineShown = regions != null && offlineOpen && !sheetTakesMap
                BoxWithConstraints(
                    Modifier
                        .fillMaxSize()
                        // Under an open panel the controls are out of TalkBack's reach, as under a modal sheet.
                        .then(if (layersShown || offlineShown || mapDataOpen) Modifier.clearAndSetSemantics {} else Modifier)
                        .windowInsetsPadding(WindowInsets.safeDrawing)
                        .padding(MapControlMargin),
                ) {
                    // The bar takes the width a phone has; on a wide screen it keeps the panel's width. While
                    // a phone types on the search page, that page has the only search field. A tap on the
                    // empty map slides it up and away (the map alone).
                    val barWidth = if (wide && search != null) Modifier.width(SidePanelWidth) else Modifier.fillMaxWidth()
                    AnimatedVisibility(
                        visible = shown.bar,
                        // Without search, Settings alone keeps the screen's top end.
                        modifier = Modifier.align(Alignment.TopStart).then(barWidth),
                        enter = slideInVertically(Motion.spatial()) { -it } + fadeIn(Motion.effects()),
                        exit = slideOutVertically(Motion.spatial()) { -it } + fadeOut(Motion.effects()),
                    ) {
                        if (search == null) {
                            Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopEnd) {
                                MapButton(
                                    icon = AppIcons.Settings,
                                    contentDescription = settingsLabel(updateReady),
                                    onClick = onOpenSettings,
                                    badge = updateReady,
                                )
                            }
                        } else if (!wide && mode == SearchMode.Editing) {
                            Spacer(Modifier.height(SearchBarHeight))
                        } else {
                            SearchBar(
                                state = search.state,
                                actions = search.actions,
                                hint = searchHint,
                                endActions = {
                                    if (offline) {
                                        // With the regions, the icon opens the offline sheet; without, the route says why.
                                        IconButton(onClick = if (regions != null) ({ offlineOpen = true }) else controls.onOfflineIcon) {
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
                                    SettingsInBar(updateReady, onOpenSettings)
                                },
                            )
                        }
                    }
                    val searchPanel = search != null && wide && (mode == SearchMode.Editing || mode == SearchMode.Results)
                    val panelShown = searchPanel || pagePanel
                    Column(
                        modifier =
                            Modifier
                                .align(if (panelShown) Alignment.TopEnd else Alignment.TopCenter)
                                .padding(top = SearchBarHeight + Space.sm)
                                .padding(start = if (panelShown) SidePanelWidth + MapControlMargin else 0.dp)
                                .widthIn(max = 480.dp)
                                .onSizeChanged { bannersHeight = with(density) { it.height.toDp() } },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(Space.sm),
                    ) {
                        if (mapUnavailable) {
                            FadingControl(shown.urgentNotice) {
                                MapUnavailableNotice(
                                    onRetry = onRetryMap,
                                    modifier =
                                        Modifier.underSheet(unavailableCovered) {
                                            unavailableTop =
                                                it
                                        },
                                )
                            }
                        }
                        // "The map could not load" already says why the map is blank: the two never show together.
                        regions?.notice?.takeUnless { mapUnavailable && it == RegionNotice.NoMap }?.let { notice ->
                            // "No map of this area" says why the map is blank, as "The map could not load": it
                            // stays in the map alone. The download chip fades with the buttons. A sheet raised
                            // over it covers it: TalkBack does not reach it there either.
                            FadingControl(if (notice == RegionNotice.NoMap) shown.urgentNotice else shown.notice) {
                                RegionNoticeChip(
                                    notice,
                                    onTap = regions.onNoticeTap,
                                    onDismiss = regions.onDismissNotice,
                                    modifier = Modifier.underSheet(chipCovered) { chipTop = it },
                                )
                            }
                        }
                        // In Offline mode or without a connection the offline icon says it once: no list of missing parts.
                        if (missing.isNotEmpty() && !offline) {
                            FadingControl(shown.notice) { DegradedBanner(missing, Modifier.underSheet(bannerCovered) { bannerTop = it }) }
                        }
                    }
                    // Under the bar and the notices, in the middle of the map left in view (beside a wide
                    // screen's panel); not over a place's card or page, which are about one place.
                    if (search != null && search.state.canSearchThisArea && placeCard == null && placePage == null) {
                        SearchThisAreaButton(
                            onClick = search.actions.onSearchThisArea,
                            modifier =
                                Modifier
                                    .align(Alignment.TopCenter)
                                    .padding(start = if (searchPanel) SidePanelWidth + MapControlMargin else 0.dp)
                                    .padding(
                                        top =
                                            SearchBarHeight + Space.sm +
                                                if (bannersHeight >
                                                    0.dp
                                                ) {
                                                    bannersHeight + Space.sm
                                                } else {
                                                    0.dp
                                                },
                                    ).underSheet(pillCovered) { pillTop = it },
                        )
                    }
                    if (pagePanel) {
                        placePage.panel(
                            Modifier
                                .align(Alignment.TopStart)
                                .padding(top = SearchBarHeight + Space.sm)
                                .width(SidePanelWidth)
                                .height(maxHeight - SearchBarHeight - Space.sm),
                        )
                    } else if (searchPanel) {
                        // Floats over the map like the bar above it: the same edge in dark (MapSurfaces). The
                        // credits chip beside it names the results' sources in Map data.
                        Surface(
                            modifier =
                                Modifier
                                    .align(Alignment.TopStart)
                                    .padding(top = SearchBarHeight + Space.sm)
                                    .width(SidePanelWidth)
                                    .heightIn(max = maxHeight - SearchBarHeight - Space.sm - BottomControlsHeight - MapControlMargin),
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
                            )
                        }
                    }
                    // Bottom up: the place card, then the credits and the round buttons above it, then
                    // snackbars. With the results sheet they ride on its top edge instead.
                    if (!sheetShown && !pageSheet) {
                        Column(
                            modifier = Modifier.align(Alignment.BottomCenter).fillMaxWidth(),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            // Beside a place or search panel, which takes the start side down to them.
                            BottomControls(
                                credits = attribution,
                                onOpenMapData = openMapData,
                                buttons = buttons,
                                snackbarHostState = snackbarHostState,
                                creditsStart = if (pagePanel || searchPanel) SidePanelWidth + MapControlMargin else 0.dp,
                                // The open layers panel shows them over itself, where they are seen and TalkBack reaches them.
                                snackbars = !layersShown && !mapDataOpen,
                                myLocationModifier =
                                    if (placeCard != null) {
                                        Modifier.onGloballyPositioned { button ->
                                            val map = screen.coordinates?.takeIf { it.isAttached } ?: return@onGloballyPositioned
                                            val top = map.localPositionOf(button, Offset.Zero).y
                                            reportCover(with(density) { (map.size.height - top).toDp() })
                                        }
                                    } else {
                                        Modifier
                                    },
                            )
                            if (placeCard != null) {
                                Box(Modifier.padding(top = MapButtonGap)) { placeCard() }
                            }
                        }
                    }
                }
                if (sheetShown) {
                    val insets = WindowInsets.safeDrawing.asPaddingValues()
                    val ride = remember { RideFade() }
                    ResultsSheet(
                        height = screenHeight,
                        topSpace = insets.calculateTopPadding() + MapControlMargin + SearchBarHeight + Space.sm,
                        bottomInset = insets.calculateBottomPadding(),
                        sheetModifier = reportsSheetTop,
                        rest = resultsSheetRest(search.state, search.recents),
                        ride = ride,
                        above = {
                            Box(Modifier.padding(horizontal = MapControlMargin).padding(bottom = MapButtonGap)) {
                                BottomControls(
                                    attribution,
                                    openMapData,
                                    ridingButtons,
                                    snackbarHostState,
                                    snackbars = !mapDataOpen,
                                    ride = ride,
                                )
                            }
                        },
                    ) { list, onFirstRowEnd ->
                        SearchList(
                            search.state,
                            search.recents,
                            search.userLocation,
                            search.actions,
                            contentPadding = PaddingValues(bottom = Space.sm),
                            now = search.now,
                            onFirstRowEnd = onFirstRowEnd,
                            listState = list,
                        )
                    }
                }
                if (pageSheet) {
                    // The place sheet at the bottom edge, the credits and the buttons riding on it (gone while
                    // the sheet takes the whole screen), up to under the search bar.
                    val insets = WindowInsets.safeDrawing.asPaddingValues()
                    val underBar = insets.calculateTopPadding() + MapControlMargin + SearchBarHeight + Space.sm
                    val ride = remember { RideFade() }
                    PlaceSheetWithControls(
                        topSpace = underBar,
                        bottomSpace = insets.calculateBottomPadding() + Space.sm,
                        onMapBottom = { bottom -> report(DpRect(0.dp, roomTop, screenWidth, bottom)) },
                        ride = ride,
                        controls = {
                            if (!placePage.full) {
                                Box(Modifier.padding(horizontal = MapControlMargin).padding(bottom = MapButtonGap)) {
                                    BottomControls(
                                        attribution,
                                        openMapData,
                                        ridingButtons,
                                        snackbarHostState,
                                        snackbars = false,
                                        ride = ride,
                                    )
                                }
                            }
                        },
                        sheet = { Box(reportsSheetTop) { placePage.sheet(screenHeight - underBar, insets.calculateBottomPadding()) } },
                        // The sheet's own host, always laid out: a write's Undo or its failure shows at every stop.
                        snackbars = { SnackbarHost(snackbarHostState, Modifier.padding(horizontal = MapControlMargin)) },
                        modifier = Modifier.fillMaxSize(),
                    )
                }
                if (search != null && searchPage) {
                    SearchPage(search, hint = searchHint)
                }
                // Over the place page, as Google Maps' start field opens its own search: the whole screen on a
                // phone, the place panel's side of a wide screen, the route still on the map beside it.
                if (startSearch != null) {
                    if (wide) {
                        SearchPage(
                            startSearch.search,
                            Modifier
                                .fillMaxHeight()
                                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
                                // Far from the screen's end edge: a navigation bar or cutout there pads nothing.
                                .consumeWindowInsets(WindowInsets.safeDrawing.only(WindowInsetsSides.End))
                                .width(SidePanelWidth + MapControlMargin * 2),
                            hint = startSearch.hint,
                            shadowElevation = Elevation.raised,
                        )
                    } else {
                        SearchPage(startSearch.search, hint = startSearch.hint)
                    }
                }
                // Over everything else, as a modal sheet; opened from the Layers button, which shows where my
                // location does not ride on a sheet (the map alone, with a place card, beside a tablet's panel).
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
                        snackbars = { PanelSnackbars(snackbarHostState) },
                    )
                }
                if (layers != null) {
                    if (layersShown) SystemBack { layersOpen = false }
                    MapLayersPanel(
                        visible = layersShown,
                        ui = layers,
                        onClose = { layersOpen = false },
                        snackbars = { PanelSnackbars(snackbarHostState) },
                    )
                }
            }
        }
        if (mapDataOpen) SystemBack { mapDataOpen = false }
        // Guidance and the place sheet keep their own snackbar host in sight: one host at a time.
        val ownHost = guidance != null || (placePage != null && !wide && areaPicker == null)
        MapDataPanel(
            visible = mapDataOpen,
            ui = dataUi,
            onClose = { mapDataOpen = false },
            snackbars = { if (!ownHost) PanelSnackbars(snackbarHostState) },
        )
    }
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

private fun settingsLabel(updateReady: Boolean) = if (updateReady) "Settings, update ready" else "Settings"

/** Settings at the bar's end, with the update dot while [updateReady]. */
@Composable
private fun SettingsInBar(
    updateReady: Boolean,
    onOpenSettings: () -> Unit,
) {
    Box {
        IconButton(onClick = onOpenSettings) {
            Icon(AppIcons.Settings, contentDescription = settingsLabel(updateReady), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (updateReady) UpdateDot(Modifier.align(Alignment.TopEnd).padding(top = Space.xs, end = Space.xs))
    }
}

/**
 * The 10 dp update dot, ringed in the control's colour so it stands out on any map; Material's 6 dp
 * badge dot was hard to see. The words say it to TalkBack.
 */
@Composable
private fun UpdateDot(modifier: Modifier = Modifier) {
    Box(
        modifier
            .size(14.dp)
            .border(2.dp, MapSurfaces.control, CircleShape)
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
 * Where the map left in view starts, under a safe area of [safeTop]: under the search bar, or under
 * the notices below it when they are [bannersHeight] tall. Across the room's whole width, though the
 * notices are narrower on a wide screen: simpler than cutting out their shape, and it costs at most
 * their height.
 */
internal fun uncoveredMapTop(
    safeTop: Dp,
    bannersHeight: Dp,
): Dp {
    val underBar = safeTop + MapControlMargin + SearchBarHeight + Space.sm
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
    direction: LayoutDirection,
): DpRect {
    val insets = WindowInsets.safeDrawing.asPaddingValues()
    val left = insets.calculateLeftPadding(direction)
    val right = width - insets.calculateRightPadding(direction)
    val panelEdge = MapControlMargin + SidePanelWidth
    return DpRect(
        left = if (direction == LayoutDirection.Ltr) left + panelEdge else left,
        top = top,
        right = if (direction == LayoutDirection.Ltr) right else right - panelEdge,
        bottom = height - insets.calculateBottomPadding() - MapControlMargin - BottomControlsHeight,
    )
}

/**
 * The place sheet at the bottom with [controls] (credits, the round buttons) riding on its top edge.
 * As with search's results sheet, the controls fade out over the [RideFadeSpan] before their top
 * would reach into [topSpace] under the search bar, and are left out (not drawn, not touchable)
 * from there up: at the full stop, and while the sheet is dragged or animates that far ([ride] is
 * told how far they are faded). [snackbars] are always shown: above the controls while they ride on
 * the sheet, else at the bottom of the screen over the sheet, [bottomSpace] above the edge. Each time
 * it places them, [onMapBottom] is told where the map above them ends: the controls' top, else the sheet's.
 */
@Composable
internal fun PlaceSheetWithControls(
    topSpace: Dp,
    bottomSpace: Dp,
    controls: @Composable () -> Unit,
    sheet: @Composable () -> Unit,
    snackbars: @Composable () -> Unit,
    modifier: Modifier = Modifier,
    onMapBottom: (Dp) -> Unit = {},
    ride: RideFade? = null,
) {
    Layout(contents = listOf(controls, sheet, snackbars), modifier = modifier) {
        (controlsMeasurables, sheetMeasurables, snackbarMeasurables),
        constraints,
        ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val placedSheet = sheetMeasurables.first().measure(loose)
        val placedControls = controlsMeasurables.firstOrNull()?.measure(loose)
        val placedSnackbar = snackbarMeasurables.firstOrNull()?.measure(loose)
        layout(constraints.maxWidth, constraints.maxHeight) {
            val top = topSpace.roundToPx()
            val sheetTop = constraints.maxHeight - placedSheet.height
            placedSheet.place(0, sheetTop)
            val alpha = placedControls?.let { rideAlpha(sheetTop - it.height, top, RideFadeSpan.roundToPx()) } ?: 0f
            ride?.alpha = alpha
            val shownControls = placedControls?.takeIf { alpha > 0f }
            shownControls?.placeWithLayer(0, sheetTop - shownControls.height) { this.alpha = alpha }
            onMapBottom((sheetTop - (shownControls?.height ?: 0)).toDp())
            if (placedSnackbar != null) {
                val aboveControls = shownControls?.let { sheetTop - it.height - placedSnackbar.height }?.takeIf { it >= top }
                val y = aboveControls ?: (constraints.maxHeight - bottomSpace.roundToPx() - placedSnackbar.height)
                placedSnackbar.place((constraints.maxWidth - placedSnackbar.width) / 2, y)
            }
        }
    }
}

/** The round buttons as the screen shows them now: what [shown] leaves, with the live map's [controls]. */
internal class MapButtons(
    val shown: ChromeShown,
    val controls: MapControlsUi,
    val zoomShown: Boolean,
    val onMyLocation: () -> Unit,
    val layers: MapLayersUi?,
    val onOpenLayers: () -> Unit,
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
    /** False where the screen shows its snackbars elsewhere (the place sheet and the panels have their own host). */
    snackbars: Boolean = true,
    myLocationModifier: Modifier = Modifier,
    ride: RideFade? = null,
) {
    val riding by remember(ride) { derivedStateOf { ride == null || ride.alpha >= 0.5f } }
    val shown = buttons.shown
    Column(Modifier.fillMaxWidth().then(if (riding) Modifier else Modifier.clearAndSetSemantics {})) {
        if (snackbars) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = MapButtonGap),
            )
        }
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Bottom) {
            Column(Modifier.weight(1f).padding(start = creditsStart)) {
                if (shown.bar) buttons.controls.scaleBar?.let { scaleBar -> Box(Modifier.padding(bottom = Space.sm)) { scaleBar() } }
                CreditsChip(credits, onClick = onOpenMapData, enabled = riding)
            }
            Spacer(Modifier.width(MapButtonGap))
            Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(MapButtonGap)) {
                AnimatedVisibility(shown.compass, enter = fadeIn(Motion.effects()), exit = fadeOut(Motion.effects())) {
                    Compass(buttons.controls.bearing, buttons.controls.onNorthUp, enabled = riding)
                }
                if (buttons.zoomShown) {
                    FadingControl(shown.buttons) { ZoomButtons(buttons.controls.onZoomIn, buttons.controls.onZoomOut, enabled = riding) }
                }
                buttons.layers?.let { layers ->
                    FadingControl(shown.buttons) {
                        // Tinted while a layer is on, as the voice switch is while it speaks.
                        MapButton(
                            icon = AppIcons.Layers,
                            contentDescription = "Map layers",
                            onClick = buttons.onOpenLayers,
                            tinted = layers.streetPhotos,
                            stateDescription = if (layers.streetPhotos) "Street-level photos on" else null,
                            enabled = riding,
                        )
                    }
                }
                FadingControl(shown.buttons, myLocationModifier) {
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
        }
    }
}

/** How far the controls riding on a sheet are faded, by a [RideFadeSpan] over the search bar: 1 is shown, 0 gone. */
@Stable
internal class RideFade {
    var alpha by mutableFloatStateOf(1f)
}

/** Over this span before their top would reach under the search bar, the controls riding on a sheet fade out. */
internal val RideFadeSpan = 64.dp

/** The alpha of controls whose top is at [controlsTop], [span] or more under [limit] wholly shown, at it gone (pixels). */
internal fun rideAlpha(
    controlsTop: Int,
    limit: Int,
    span: Int,
): Float = if (span <= 0) (if (controlsTop >= limit) 1f else 0f) else ((controlsTop - limit).toFloat() / span).coerceIn(0f, 1f)

/**
 * The map while a route guides the user, as Google Maps' and CoMaps' navigation: the next step's
 * banner on top (the missing parts of the app named under it), the time left and End at the bottom
 * over the credits chip; no search bar or place page. Nothing fades while the user looks around. On
 * a wide screen both keep a panel's width at the start, as the place panel, so the map ahead of the
 * user stays in view.
 */
@Composable
private fun GuidanceOverlay(
    guidance: GuidanceUi,
    attribution: List<AttributionLink>,
    missing: Set<ServicePart>,
    snackbarHostState: SnackbarHostState,
    onOpenMapData: () -> Unit,
) {
    StatusBarScrim()
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            // Guidance keeps its 12 dp margin until the route slice rebuilds its banner and bar: at the
            // largest font "3 min · 870 m" fits its line only in that width.
            .padding(MapButtonGap),
    ) {
        val wide = maxWidth >= SidePanelMinWidth
        val width = if (wide) Modifier.width(SidePanelWidth) else Modifier.fillMaxWidth()
        Column(Modifier.align(Alignment.TopStart).then(width), verticalArrangement = Arrangement.spacedBy(Space.sm)) {
            GuidanceBanner(guidance)
            if (missing.isNotEmpty()) DegradedBanner(missing)
        }
        Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = MapButtonGap),
            )
            GuidanceBar(guidance, width)
            CreditsChip(attribution, onClick = onOpenMapData, modifier = Modifier.padding(top = Space.sm))
        }
    }
}

/** A soft shade under the status bar, so its icons stay readable over any map. */
@Composable
private fun StatusBarScrim() {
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
 * Typing on a phone: a page over the map with the bar on top (saying [hint] while empty) and the list
 * under it; [modifier] for a page narrower than the screen.
 */
@Composable
private fun SearchPage(
    search: MapSearch,
    modifier: Modifier = Modifier.fillMaxSize(),
    hint: String = SEARCH_HINT,
    shadowElevation: Dp = Elevation.none,
) {
    Surface(modifier, color = MaterialTheme.colorScheme.surface, shadowElevation = shadowElevation) {
        Column(Modifier.windowInsetsPadding(WindowInsets.safeDrawing)) {
            SearchBar(
                state = search.state,
                actions = search.actions,
                elevated = false,
                modifier = Modifier.padding(MapControlMargin),
                hint = hint,
            )
            SearchDivider()
            SearchList(
                search.state,
                search.recents,
                search.userLocation,
                search.actions,
                modifier = Modifier.weight(1f).imePadding(),
                credits = search.credits,
                now = search.now,
            )
        }
    }
}

/**
 * A round button over the map, 48 dp, its icon in `primary` when [tinted]. While not [enabled] (faded
 * on a sheet that rises) it takes no tap.
 */
@Composable
private fun MapButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    tinted: Boolean = false,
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
            color = MapSurfaces.control,
            border = MapSurfaces.edge,
            contentColor = if (tinted) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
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
 * Says that no map style could load, with Retry beside the text when the text fits on one line beside
 * it (a tablet at the normal font), else under it at the end: beside a wrapped text, 'connection.'
 * would go alone on a second line on a phone, and at 200 % font the text would get three lines of two
 * words. See [NoteWithAction].
 */
@Composable
private fun MapUnavailableNotice(
    onRetry: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier,
        shape = MaterialTheme.shapes.large,
        color = MapSurfaces.notice,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        NoteWithAction(
            note = {
                // The end padding keeps the text 16 dp from the notice's end edge, as from its start, when
                // it takes the whole width; beside Retry it is the gap between them. The same padding
                // above and below keeps the text centred on Retry's line when they share one.
                Text(
                    text = "The map could not load. Check your connection.",
                    style = MaterialTheme.typography.bodyMedium,
                    modifier = Modifier.padding(top = Space.sm, bottom = Space.sm, end = Space.sm),
                )
            },
            action = { TextButton(onClick = onRetry) { Text("Retry") } },
            modifier = Modifier.padding(start = Space.lg, end = Space.sm, top = Space.xs, bottom = Space.xs),
        )
    }
}

/**
 * The height the phone results sheet rests at for [state] ([ResultsSheet]'s `rest`): its lowest while
 * the list holds only the line on why nothing is listed (and the chips over it), so the map stays in
 * view (a kind of place's marks are the answer there); half once there are results; null while a
 * search with nothing listed yet still runs, or a kind of place's list may still get the places the
 * map marks ([SearchState.marksRead]), so the sheet does not go one way only to come back.
 */
internal fun resultsSheetRest(
    state: SearchState,
    recents: List<RecentSearch>,
): SheetHeight? =
    when {
        recentsFor(state, recents) != null -> SheetHeight.Half
        state.listed.isNotEmpty() -> SheetHeight.Half
        state.searching || (state.categoryOnMap != null && !state.marksRead) -> null
        statusLine(state) != null -> SheetHeight.Peek
        else -> null
    }

/** Where a layout was last placed: read when another one is, without a recomposition. */
private class Placed {
    var coordinates: LayoutCoordinates? = null
}
