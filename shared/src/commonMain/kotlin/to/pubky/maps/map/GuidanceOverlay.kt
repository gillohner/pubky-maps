package to.pubky.maps.map

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.routing.ALONG_ROUTE_RESULTS_MAX_HEIGHT
import to.pubky.maps.routing.AlongRouteResultsSheet
import to.pubky.maps.routing.AlongRouteTilesSheet
import to.pubky.maps.routing.CameraWarningStrip
import to.pubky.maps.routing.GuidanceBanner
import to.pubky.maps.routing.GuidanceBar
import to.pubky.maps.routing.GuidanceHazardCard
import to.pubky.maps.routing.GuidanceSearchUi
import to.pubky.maps.routing.GuidanceStopsCard
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.GuidedPlaceCard
import to.pubky.maps.routing.TravelMode
import to.pubky.maps.routing.VoiceSwitch
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Motion
import to.pubky.maps.ui.SidePanelMinWidth
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.sidePanelWidth

/**
 * The map while a route guides the user, as Google Maps' and CoMaps' navigation: the next step's
 * banner on top ([notice], the one notice guidance has, under it), the time left and **End** in a bar at
 * the bottom, and over the bar the credits chip at the start and the round buttons at the end: the
 * voice's switch where the phone can speak, and over it **Re-centre** once the user moved the map
 * and, on top, **Report hazard** where reports can be posted; its card takes the bar's place.
 * No search bar, Layers or compass; nothing fades while the user looks around. On a wide screen the
 * banner and the bar keep the side panel's width at the start, so the map ahead of the user stays in
 * view, with the credits beside the bar and the buttons at the screen's end.
 *
 * It is composed whether a route guides or not ([guidance] null): the banner slides in from the top
 * and the bar from the bottom when guidance starts, and out again when it ends, showing what they
 * last said meanwhile.
 */
@Composable
fun GuidanceOverlay(
    guidance: GuidanceUi?,
    attribution: List<AttributionLink>,
    snackbarHostState: SnackbarHostState,
    onOpenMapData: () -> Unit,
    snackbars: Boolean = true,
    showStops: Boolean = true,
    creditsEnabled: Boolean = true,
    notice: @Composable () -> Unit,
) {
    // What guidance last showed, for the banner and the bar while they leave.
    var kept by remember { mutableStateOf(guidance) }
    if (guidance != null) kept = guidance
    val ui = guidance ?: kept ?: return
    val guiding = guidance != null
    val searchUi = ui.alongRouteSearch
    val searchOpen = searchUi?.state?.open == true
    val activeResultsUi = searchUi?.takeIf { searchOpen && it.state.showingResults }
    val searchShowingResults = activeResultsUi != null
    val stopsAhead = if (!showStops || ui.directions.mode == TravelMode.Transit) emptyList() else ui.directions.stopsAhead
    var wasGuiding by rememberSaveable { mutableStateOf(guiding) }
    var stopsExpanded by rememberSaveable { mutableStateOf(false) }
    if (guiding && !wasGuiding) stopsExpanded = false
    wasGuiding = guiding
    val showRecenter =
        !ui.following &&
            (
                !searchShowingResults ||
                    !activeResultsUi.state.loading ||
                    activeResultsUi.state.results.any { it.result.place.point != null }
            )
    if (guiding) StatusBarScrim()
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(MapControlMargin),
    ) {
        val density = LocalDensity.current
        val largeFont = density.fontScale >= 1.5f
        val wide = maxWidth >= SidePanelMinWidth
        val panelWidth = sidePanelWidth(maxWidth)
        val width = if (wide) Modifier.width(panelWidth) else Modifier.fillMaxWidth()
        val hasCameraWarning = ui.directions.cameraWarning != null
        val cameraWarningReserve = if (hasCameraWarning) (if (largeFont) 84.dp else 52.dp) else 0.dp
        val bannerReserve =
            cameraWarningReserve +
                if (wide) {
                    if (largeFont) 184.dp else 128.dp
                } else if (largeFont) {
                    // Leave room for the top turn banner plus the floating credits/buttons row above the bottom sheet.
                    336.dp
                } else {
                    216.dp
                }
        val resultsSheetMaxHeight = (maxHeight - bannerReserve).coerceAtLeast(156.dp)
        val sideOverlayAtTopEnd = wide && resultsSheetMaxHeight < 264.dp
        val resultsListMaxHeight =
            minOf(
                ALONG_ROUTE_RESULTS_MAX_HEIGHT * density.fontScale.coerceIn(1f, 1.45f),
                (resultsSheetMaxHeight - if (wide) 112.dp else 156.dp).coerceAtLeast(56.dp),
            )
        AnimatedVisibility(
            visible = guiding && (!searchOpen || searchShowingResults),
            modifier = Modifier.align(Alignment.TopStart).then(width),
            enter = slideInVertically(Motion.spatial()) { -it } + fadeIn(Motion.effects()),
            exit = slideOutVertically(Motion.spatial()) { -it } + fadeOut(Motion.effectsFast()),
        ) {
            Column {
                GuidanceBanner(ui)
                CameraWarningStrip(ui.directions.cameraWarning)
                notice()
            }
        }
        AnimatedVisibility(
            visible = guiding,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(),
            enter = slideInVertically(Motion.spatial()) { it } + fadeIn(Motion.effects()),
            exit = slideOutVertically(Motion.spatial()) { it } + fadeOut(Motion.effectsFast()),
        ) {
            Column {
                // One host at a time: while the bar leaves or a modal panel covers guidance, the active host shows the messages.
                if (guiding && snackbars) {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = MapButtonGap),
                    )
                }
                val buttons: @Composable () -> Unit = {
                    Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(MapButtonGap)) {
                        // On top of the column, far from End, which stops guidance without asking.
                        if (!searchOpen) {
                            ui.onReportHazard?.let { report ->
                                MapButton(icon = AppIcons.Warning, contentDescription = "Report hazard", onClick = report)
                            }
                        }
                        AnimatedVisibility(
                            visible = showRecenter,
                            enter = scaleIn(Motion.spatialFast(), initialScale = 0.8f) + fadeIn(Motion.effects()),
                            exit = scaleOut(Motion.spatialFast(), targetScale = 0.8f) + fadeOut(Motion.effectsFast()),
                        ) {
                            MapButton(icon = AppIcons.Navigation, contentDescription = "Re-centre", onClick = ui.onRecenter, filled = true)
                        }
                        ui.voice?.let { VoiceSwitch(it, ui.onVoiceChange) }
                        // Not while the report card is open: search would hide the banner and take the bar's place.
                        if (!searchOpen && ui.reportHazard == null) {
                            ui.onSearchAlongRoute?.let { openSearch ->
                                MapButton(icon = AppIcons.Search, contentDescription = "Search along route", onClick = openSearch)
                            }
                        }
                    }
                }
                val credits: @Composable () -> Unit = { CreditsChip(attribution, onClick = onOpenMapData, enabled = creditsEnabled) }
                AlongRouteResultsBottomLayout(
                    wide = wide,
                    aboveCard = {
                        if (!searchOpen && !sideOverlayAtTopEnd && ui.reportHazard == null) {
                            ui.guidedPlace?.let { place ->
                                GuidedPlaceCard(
                                    place,
                                    (if (wide) width else Modifier).padding(bottom = MapButtonGap),
                                )
                            }
                        }
                    },
                    primaryBottom = {
                        val report = ui.reportHazard?.takeIf { guiding }
                        if (report != null) {
                            // In the bar's place: the next turn's banner and the voice's switch stay in view.
                            GuidanceHazardCard(
                                ui = report,
                                modifier = (if (wide) width else Modifier).heightIn(max = resultsSheetMaxHeight),
                            )
                        } else if (activeResultsUi != null) {
                            AlongRouteResultsSheet(
                                ui = activeResultsUi,
                                maxListHeight = resultsListMaxHeight,
                                active = guiding && searchShowingResults,
                                modifier = (if (wide) width else Modifier).heightIn(max = resultsSheetMaxHeight),
                            )
                        } else {
                            GuidanceBar(
                                ui = ui,
                                modifier = (if (wide) width else Modifier).heightIn(max = resultsSheetMaxHeight),
                                showStops = showStops && !searchOpen && ui.guidedPlace == null,
                                stopsExpanded = stopsExpanded,
                                onStopsExpandedChange = { stopsExpanded = it },
                                renderStops = showStops && !sideOverlayAtTopEnd,
                            )
                        }
                    },
                    credits = credits,
                    buttons = buttons,
                )
            }
        }
        if (sideOverlayAtTopEnd) {
            var keptPlace by remember { mutableStateOf(ui.guidedPlace) }
            if (ui.guidedPlace != null) keptPlace = ui.guidedPlace
            val buttonColumn = TouchTarget + MapButtonGap
            val endRoom = (maxWidth - panelWidth - MapControlMargin).coerceAtLeast(0.dp)
            val besideButtons = endRoom - buttonColumn >= 200.dp
            val topEndWidth = minOf(panelWidth, if (besideButtons) endRoom - buttonColumn else endRoom)
            val topEndReserve =
                if (besideButtons) {
                    (if (largeFont) 72.dp else TouchTarget) + MapButtonGap
                } else {
                    (TouchTarget * 3) + (MapButtonGap * 3)
                }
            val topEndMaxHeight = (maxHeight - topEndReserve).coerceAtLeast(0.dp)
            val topEndModifier =
                Modifier
                    .align(Alignment.TopEnd)
                    .then(if (besideButtons) Modifier.padding(end = buttonColumn) else Modifier)
                    .width(topEndWidth)
                    .heightIn(max = topEndMaxHeight)
            AnimatedVisibility(
                visible = guiding && !searchOpen && ui.guidedPlace != null,
                modifier = topEndModifier,
                enter = slideInVertically(Motion.spatial()) { -it } + fadeIn(Motion.effects()),
                exit = slideOutVertically(Motion.spatial()) { -it } + fadeOut(Motion.effectsFast()),
            ) {
                keptPlace?.let { place -> GuidedPlaceCard(place) }
            }
            AnimatedVisibility(
                visible = guiding && !searchOpen && ui.guidedPlace == null && stopsAhead.isNotEmpty(),
                modifier = topEndModifier,
                enter = slideInVertically(Motion.spatial()) { -it } + fadeIn(Motion.effects()),
                exit = slideOutVertically(Motion.spatial()) { -it } + fadeOut(Motion.effectsFast()),
            ) {
                GuidanceStopsCard(
                    ui = ui,
                    expanded = stopsExpanded,
                    onExpandedChange = { stopsExpanded = it },
                )
            }
        }
        val searchMaxHeight =
            if (wide) {
                (maxHeight - if (largeFont) 156.dp else 132.dp).coerceAtLeast(160.dp)
            } else {
                (maxHeight - if (largeFont) 236.dp else 172.dp).coerceAtLeast(200.dp)
            }
        val tilesVisible = guiding && searchOpen && !searchShowingResults
        AnimatedVisibility(
            visible = tilesVisible,
            modifier = Modifier.align(Alignment.TopStart).then(width).heightIn(max = searchMaxHeight),
            enter = slideInVertically(Motion.spatial()) { -it } + fadeIn(Motion.effects()),
            exit = slideOutVertically(Motion.spatial()) { -it } + fadeOut(Motion.effectsFast()),
        ) {
            if (searchUi != null) {
                AlongRouteTilesSheet(searchUi, active = tilesVisible)
            }
        }
    }
}

/**
 * Planned-route **Overnight near 20:00** bottom sheet overlay shown while not guiding: shares
 * [AlongRouteResultsBottomLayout] with [GuidanceOverlay] so phone and tablet show the results
 * sheet, credits chip, and map controls cleanly without covering the 20:00 pins.
 */
@Composable
fun PlannedAlongRouteOverlay(
    searchUi: GuidanceSearchUi?,
    attribution: List<AttributionLink>,
    snackbarHostState: SnackbarHostState,
    onOpenMapData: () -> Unit,
    buttons: @Composable () -> Unit,
    snackbars: Boolean = true,
) {
    var kept by remember { mutableStateOf(searchUi) }
    if (searchUi != null) kept = searchUi
    val shown = searchUi ?: kept ?: return
    val visible = searchUi != null
    if (visible) StatusBarScrim()
    var narrowButtonsRowHeightPx by remember { mutableIntStateOf(0) }
    BoxWithConstraints(
        Modifier
            .fillMaxSize()
            .windowInsetsPadding(WindowInsets.safeDrawing)
            .padding(MapControlMargin),
    ) {
        val density = LocalDensity.current
        val largeFont = density.fontScale >= 1.5f
        val wide = maxWidth >= SidePanelMinWidth
        val panelWidth = sidePanelWidth(maxWidth)
        val width = if (wide) Modifier.width(panelWidth) else Modifier.fillMaxWidth()
        val bottomRowReserve =
            if (wide) {
                0.dp
            } else if (narrowButtonsRowHeightPx > 0) {
                with(density) { narrowButtonsRowHeightPx.toDp() }
            } else {
                TouchTarget + MapButtonGap
            }
        val topReserve =
            if (wide) {
                48.dp
            } else {
                maxOf(if (largeFont) 156.dp else 120.dp, 48.dp + bottomRowReserve)
            }
        val resultsSheetMaxHeight = (maxHeight - topReserve).coerceAtLeast(156.dp)
        val resultsListMaxHeight =
            minOf(
                ALONG_ROUTE_RESULTS_MAX_HEIGHT * density.fontScale.coerceIn(1f, 1.45f),
                (resultsSheetMaxHeight - if (wide) 112.dp else 156.dp).coerceAtLeast(56.dp),
            )
        AnimatedVisibility(
            visible = visible,
            modifier = Modifier.align(Alignment.BottomStart).fillMaxWidth(),
            enter = slideInVertically(Motion.spatial()) { it } + fadeIn(Motion.effects()),
            exit = slideOutVertically(Motion.spatial()) { it } + fadeOut(Motion.effectsFast()),
        ) {
            Column {
                if (visible && snackbars) {
                    SnackbarHost(
                        hostState = snackbarHostState,
                        modifier = Modifier.align(Alignment.CenterHorizontally).padding(bottom = MapButtonGap),
                    )
                }
                AlongRouteResultsBottomLayout(
                    wide = wide,
                    aboveCard = {},
                    primaryBottom = {
                        AlongRouteResultsSheet(
                            ui = shown,
                            maxListHeight = resultsListMaxHeight,
                            active = visible,
                            modifier = (if (wide) width else Modifier).heightIn(max = resultsSheetMaxHeight),
                        )
                    },
                    credits = { CreditsChip(attribution, onClick = onOpenMapData) },
                    buttons = buttons,
                    onNarrowButtonsHeightChange = { narrowButtonsRowHeightPx = it },
                )
            }
        }
    }
}

@Composable
private fun AlongRouteResultsBottomLayout(
    wide: Boolean,
    aboveCard: @Composable () -> Unit,
    primaryBottom: @Composable () -> Unit,
    credits: @Composable () -> Unit,
    buttons: @Composable () -> Unit,
    onNarrowButtonsHeightChange: (Int) -> Unit = {},
) {
    if (wide) {
        Column(Modifier.fillMaxWidth()) {
            aboveCard()
            Row(verticalAlignment = Alignment.Bottom) {
                primaryBottom()
                Spacer(Modifier.width(MapControlMargin))
                Box(Modifier.weight(1f)) { credits() }
                Spacer(Modifier.width(MapButtonGap))
                buttons()
            }
        }
    } else {
        Row(
            Modifier
                .fillMaxWidth()
                .onSizeChanged { onNarrowButtonsHeightChange(it.height) }
                .padding(bottom = MapButtonGap),
            verticalAlignment = Alignment.Bottom,
        ) {
            Box(Modifier.weight(1f)) { credits() }
            Spacer(Modifier.width(MapButtonGap))
            buttons()
        }
        aboveCard()
        primaryBottom()
    }
}
