package to.pubky.maps.map

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.compose.camera.CameraUpdate
import to.pubky.maps.config.MapLayerChoice
import to.pubky.maps.config.MapTheme
import to.pubky.maps.config.Service
import to.pubky.maps.place.DeparturesController
import to.pubky.maps.place.ForagingCell
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForagingLayer
import to.pubky.maps.place.ForagingLayerState
import to.pubky.maps.place.summarizeForests
import to.pubky.maps.routing.DirectionsController
import to.pubky.maps.search.SearchController
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SystemBack

/**
 * Whether an open theme closes, with its selection: a track, a collection, directions, guidance,
 * the offline area picker or search takes the map, and each of them needs the person's own layers
 * (emission zones, fuel prices, Bookmarks) rather than the theme's.
 */
internal fun themeClosesFor(
    trackOpen: Boolean,
    collectionOpen: Boolean,
    directionsOpen: Boolean,
    guiding: Boolean,
    areaPickerOpen: Boolean,
    searchOpen: Boolean,
): Boolean = trackOpen || collectionOpen || directionsOpen || guiding || areaPickerOpen || searchOpen

/**
 * What the map draws for [persisted], the layers the person keeps on the normal map: with [theme]
 * open only the theme's layer over the chosen map type; with none, the person's own layers again.
 */
internal fun themeDrawnLayers(
    persisted: MapLayerChoice,
    theme: MapTheme?,
): MapLayerChoice = if (theme == null) persisted else persisted.copy(details = setOf(theme.pinnedDetail))

/**
 * The Layers panel's choice: the [persisted] layers, with what [drawn] (the map's choice, not-drawn
 * parts filled in) leaves off the map counted as not drawn, so the Layers button never names a
 * layer an open theme keeps off the map.
 */
internal fun themePanelChoice(
    persisted: MapLayerChoice,
    drawn: MapLayerChoice,
): MapLayerChoice =
    persisted.copy(
        notDrawnTypes = drawn.notDrawnTypes,
        notDrawnDetails = drawn.notDrawnDetails + (persisted.details - drawn.details),
    )

/**
 * The map's [centerCell] whose local picking rules the open Nature theme asks Photon for (a tapped
 * item's cell is asked for as on the normal map). Null while nothing may be asked: no theme, no
 * connection, zoomed out, or the layer [held] for typed coordinates or a dropped pin (they never
 * leave the phone, not even as a cell).
 */
fun natureRegionCell(
    open: Boolean,
    usable: Boolean,
    zoomedOut: Boolean,
    held: Boolean,
    centerCell: ForagingCell,
): ForagingCell? = centerCell.takeIf { open && usable && !zoomedOut && !held }

/**
 * Whether Nature shows a tapped cell, forest or find instead of the area forecast: then the sheet
 * has **Back to area forecast** and Back returns there before it closes the theme.
 */
internal fun natureHasTappedItem(
    cell: ForagingForecast?,
    forest: ForagingForest?,
    find: ForagingFindArea?,
): Boolean = cell != null || forest != null || find != null

/**
 * Whether Nature's forecast for the map's centre is still coming: the layer asks Open-Meteo, or
 * the centre cell is new and the layer has not [waited] out its look at it ([natureAnswerWaitMs]).
 * Never while the forecast cannot show ([forecastVisible]) or the layer is [held]: then nothing
 * is asked.
 */
fun natureForecastLoading(
    forecastVisible: Boolean,
    held: Boolean,
    layer: ForagingLayerState?,
    waited: Boolean,
): Boolean = forecastVisible && !held && layer != null && (layer.loading || !waited)

/**
 * How long Nature gives the Foraging layer to answer for a new centre cell before it says there is
 * no forecast: a second once the layer looks at the view (the map's centre and the layer each wait
 * for the camera to rest, in either order), [NATURE_FIRST_ANSWER_MS] while it has not looked yet
 * (a view it never looks at, across the antimeridian, then ends in "No forecast here").
 */
internal fun natureAnswerWaitMs(layerLooking: Boolean): Long = if (layerLooking) NATURE_SETTLE_MS else NATURE_FIRST_ANSWER_MS

internal const val NATURE_SETTLE_MS = 1_000L
const val NATURE_FIRST_ANSWER_MS = 5_000L

/**
 * Whether Nature's wait ([natureAnswerWaitMs]) for [centerCell] has elapsed since the forecast
 * became visible ([forecastVisible]) and not [held], so staying zoomed out, offline or held never
 * expires the wait before the forecast can be asked for.
 */
@Composable
fun rememberNatureForecastWaited(
    centerCell: ForagingCell,
    forecastVisible: Boolean,
    held: Boolean,
    layerLooking: Boolean,
): Boolean {
    var waited by remember(centerCell, forecastVisible, held) { mutableStateOf(false) }
    LaunchedEffect(centerCell, forecastVisible, held, layerLooking) {
        if (!forecastVisible || held) return@LaunchedEffect
        delay(natureAnswerWaitMs(layerLooking))
        waited = true
    }
    return waited
}

/**
 * Opens [theme] on the map after closing any open search, directions, track, collection or place
 * so the theme owns the map cleanly without immediately closing itself.
 */
fun openMapTheme(
    theme: MapTheme,
    ui: MapRouteUiState,
    departures: DeparturesController?,
    search: SearchController?,
    directions: DirectionsController?,
    onCloseTrack: () -> Unit,
    onCloseCollection: (() -> Unit)?,
    onClosePlaceLink: () -> Unit,
    clearForagingSelection: () -> Unit,
) {
    clearDepartureRunNavigation(ui, departures)
    search?.close()
    directions?.close()
    onCloseTrack()
    onCloseCollection?.invoke()
    onClosePlaceLink()
    ui.tappedState.value = null
    ui.selectedEmissionZoneState.value = null
    ui.tappedTransitRouteState.value = null
    ui.tappedTransitRouteDetailsState.value = null
    ui.focusedTransitVectorStopState.value = null
    ui.transitRouteSheetStopState.value = null
    ui.choosingEndState.value = null
    ui.pickingMapEndState.value = null
    ui.pickingSpotState.value = false
    clearForagingSelection()
    ui.themeSheetStopState.value = SheetStop.Lowest
    ui.activeThemeState.value = theme
}

/** Asks Photon for [activeRegionCell]'s local picking rules only while [online] and not [layerHeld]. */
@Composable
fun NatureThemeRegionLookupEffect(
    foragingLayer: ForagingLayer?,
    activeRegionCell: ForagingCell?,
    photonServers: List<String>,
    online: Boolean,
    layerHeld: State<Boolean>,
) {
    LaunchedEffect(foragingLayer, activeRegionCell, photonServers, online, layerHeld.value) {
        val cell = activeRegionCell ?: return@LaunchedEffect
        if (online && !layerHeld.value) foragingLayer?.lookupRegion(cell, photonServers)
    }
}

/** Closes an open theme ([themeOpen]) when something else takes the map ([themeClosesFor]); never as it opens. */
@Composable
fun CloseThemeWhenMapTaken(
    themeOpen: () -> Boolean,
    trackOpen: Boolean,
    collectionOpen: Boolean,
    directionsOpen: Boolean,
    guiding: Boolean,
    areaPickerOpen: Boolean,
    searchOpen: Boolean,
    onClose: () -> Unit,
) {
    val isThemeOpen by rememberUpdatedState(themeOpen)
    val close by rememberUpdatedState(onClose)
    // One effect per taker so a true -> false transition on one never closes the theme while another is clearing.
    LaunchedEffect(trackOpen) { if (trackOpen && isThemeOpen()) close() }
    LaunchedEffect(collectionOpen) { if (collectionOpen && isThemeOpen()) close() }
    LaunchedEffect(directionsOpen) { if (directionsOpen && isThemeOpen()) close() }
    LaunchedEffect(guiding) { if (guiding && isThemeOpen()) close() }
    LaunchedEffect(areaPickerOpen) { if (areaPickerOpen && isThemeOpen()) close() }
    LaunchedEffect(searchOpen) { if (searchOpen && isThemeOpen()) close() }
}

/** Back in an open theme: from a [tapped] cell, forest or find to the area forecast first, then out of the theme. */
@Composable
fun ThemeBack(
    enabled: Boolean,
    tapped: Boolean,
    onClearTapped: () -> Unit,
    onClose: () -> Unit,
) {
    SystemBack(enabled = enabled) {
        if (tapped) onClearTapped() else onClose()
    }
}

/**
 * The open Nature theme on the map, or null: closes it when something else takes the map
 * ([themeClosesFor]), takes Back one step at a time, and builds the theme's bar and sheet from the
 * Foraging layer's state for the map's [centerCell] or the tapped item.
 */
@Composable
internal fun rememberNatureThemeUi(
    context: MapRouteOverlaysContext,
    ui: MapRouteUiState,
    map: MapRouteMapState,
    session: MapRouteSessionState,
    hasPlacePage: Boolean,
    areaPickerOpen: Boolean,
    offlineMode: Boolean,
    zoomedOut: Boolean,
    centerLat: Double,
    centerCell: ForagingCell,
): MapThemeUi? {
    val foraging = map.foraging
    val places = context.places
    val trackOpen = context.tracks.track != null
    val collectionOpen = map.collectionData != null
    val closeTheme = {
        ui.activeThemeState.value = null
        foraging.clearSelection()
    }
    CloseThemeWhenMapTaken(
        themeOpen = { ui.activeThemeState.value != null },
        trackOpen = trackOpen,
        collectionOpen = collectionOpen,
        directionsOpen = session.directionsState != null,
        guiding = session.guiding,
        areaPickerOpen = areaPickerOpen,
        searchOpen = session.searchOpen,
        onClose = closeTheme,
    )
    val activeTheme = ui.activeThemeState.value
    val tapped = natureHasTappedItem(foraging.selectedForaging, foraging.selectedForest, foraging.selectedFind)
    ThemeBack(
        enabled =
            activeTheme != null &&
                !hasPlacePage &&
                !foraging.pickingFind &&
                !areaPickerOpen &&
                !session.guiding &&
                ui.tappedTransitRouteState.value == null &&
                !collectionOpen &&
                !trackOpen &&
                !session.searchOpen,
        tapped = tapped,
        onClearTapped = foraging.closeSheets,
        onClose = closeTheme,
    )
    if (activeTheme != MapTheme.Nature) return null
    val usable = map.layerChoice.usable
    val held = session.held
    val forecastVisible = usable && !zoomedOut
    val layerLooking = foraging.layerState?.zoomedOut == false
    val waited = rememberNatureForecastWaited(centerCell, forecastVisible, held, layerLooking)
    val activeForecast =
        if (!forecastVisible) {
            null
        } else {
            foraging.selectedForaging
                ?: foraging.layerState?.cells?.firstOrNull { it.cell == centerCell }
                ?: places?.foraging?.forecastOf(centerCell)
        }
    val shownCell = foraging.selectedForaging?.cell ?: centerCell
    // A tapped forest or find shows itself, not the cell's summaries.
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
    return MapThemeUi(
        theme = MapTheme.Nature,
        pinned = MapTheme.Nature.pinnedDetail in context.layers.mapDetails,
        onPinnedChange = { pin -> context.layers.onMapDetailChange(MapTheme.Nature.pinnedDetail, pin) },
        onClose = closeTheme,
        slot =
            natureThemeSlot(
                state =
                    NatureThemeUiState(
                        usable = usable,
                        offlineMode = offlineMode,
                        zoomedOut = zoomedOut,
                        unreachable = foraging.anyLayerUnreachable,
                        loading = natureForecastLoading(forecastVisible, held, foraging.layerState, waited),
                        centerLat = centerLat,
                        forecast = activeForecast,
                        forest = foraging.selectedForest,
                        forestSummary = themeForestSummary,
                        findCell = foraging.selectedFind,
                        cellFinds = themeCellFinds,
                        findsUnreachable = foraging.findsUnreachable,
                        region = foraging.regions[foraging.activeCell ?: centerCell],
                        mushroomPickingBans = context.mushroomPickingBans,
                        credits = context.servers[Service.OpenMeteo].flatMap { it.attribution }.distinct(),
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
                                shownCell,
                            ) { target, zoom ->
                                map.scope.launch { map.moves.toPlace(target, zoom = zoom) }
                            }
                        },
                        onOpenForestPlace = { ref ->
                            foraging.closeSheets()
                            session.openTapped(ref)
                        },
                        onOpenMushroomPickingBans = context.onOpenMushroomPickingBans,
                        onClearTappedItem = if (tapped) foraging.closeSheets else null,
                    ),
                stop = ui.themeSheetStopState.value,
                onStopChange = { ui.themeSheetStopState.value = it },
            ),
    )
}
