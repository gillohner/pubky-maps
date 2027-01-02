package to.pubky.maps.android

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpRect
import to.pubky.maps.account.AccountUser
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.map.AreaPickerUi
import to.pubky.maps.map.ForagingGridPickerUi
import to.pubky.maps.map.MapChromeState
import to.pubky.maps.map.MapControlsUi
import to.pubky.maps.map.MapDataUi
import to.pubky.maps.map.MapLayersUi
import to.pubky.maps.map.MapNotice
import to.pubky.maps.map.MapPlacesFallback
import to.pubky.maps.map.MapRegionsUi
import to.pubky.maps.map.MapScreen
import to.pubky.maps.map.MapSearch
import to.pubky.maps.map.MapThemeUi
import to.pubky.maps.map.PlacePageSlot
import to.pubky.maps.map.RoutePickPrompt
import to.pubky.maps.map.StartSearch
import to.pubky.maps.map.UpdateNotice
import to.pubky.maps.map.rememberMapChromeState
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForestSummary
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.routing.GuidanceUi
import to.pubky.maps.routing.MapEmissionZoneDetail
import to.pubky.maps.status.ServicePart
import to.pubky.maps.ui.isAppDark
import kotlin.time.Instant

/**
 * The colour standing in for the map in screenshots, the land of the default styles: light near
 * OpenFreeMap Liberty's #F8F4F0, dark OpenFreeMap Dark's rgb(12,12,12). So the shots show how the
 * controls and notices stand out from the map users see (a grey dark placeholder hid near-black ones).
 */
internal fun placeholderMapColor(dark: Boolean): Color = if (dark) Color(0xFF0C0C0C) else Color(0xFFF2EFE9)

/** Flat placeholder surface standing in for MapLibre in JVM tests. */
@Composable
internal fun PlaceholderMapBox(
    modifier: Modifier = Modifier,
    dark: Boolean = isAppDark,
    showLabel: Boolean = true,
) {
    Box(
        modifier = modifier.fillMaxSize().background(placeholderMapColor(dark)),
        contentAlignment = Alignment.Center,
    ) {
        if (showLabel) {
            Text("Map", color = if (dark) Color(0xFF8A8D93) else Color(0xFF9A968E))
        }
    }
}

/**
 * [MapScreen] over a flat [PlaceholderMapBox] where MapLibre would draw, defaulting attribution
 * and required callbacks for screenshot and UI tests.
 */
@Composable
internal fun PlaceholderMap(
    placePage: PlacePageSlot? = null,
    transitRoute: PlacePageSlot? = null,
    collection: PlacePageSlot? = null,
    track: PlacePageSlot? = null,
    search: MapSearch? = null,
    layers: MapLayersUi? = null,
    attribution: List<AttributionLink> =
        ServerDefaults.lists
            .mapStyles(darkTheme = isAppDark)
            .first()
            .attribution,
    mapUnavailable: Boolean = false,
    onRetryMap: () -> Unit = {},
    onMyLocation: () -> Unit = {},
    onOpenYou: () -> Unit = {},
    modifier: Modifier = Modifier,
    you: AccountUser? = null,
    updateReady: Boolean = false,
    missing: Set<ServicePart> = emptySet(),
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    areaPicker: AreaPickerUi? = null,
    onUncoveredMap: (DpRect?) -> Unit = {},
    onSheetAtTop: (Boolean) -> Unit = {},
    onCardCover: (Dp?) -> Unit = {},
    guidance: GuidanceUi? = null,
    plannedAlongSearch: to.pubky.maps.routing.GuidanceSearchUi? = null,
    startSearch: StartSearch? = null,
    routePickPrompt: RoutePickPrompt? = null,
    mapData: MapDataUi? = null,
    controls: MapControlsUi = MapControlsUi(),
    chrome: MapChromeState = rememberMapChromeState(),
    regions: MapRegionsUi? = null,
    mapDataShown: MutableState<Boolean> = rememberSaveable { mutableStateOf(false) },
    update: UpdateNotice? = null,
    onTryAgain: () -> Unit = {},
    retrying: Set<ServicePart> = emptySet(),
    pinakesFallback: MapPlacesFallback? = null,
    foragingCell: ForagingForecast? = null,
    foragingForest: ForagingForest? = null,
    foragingForestSummary: ForestSummary? = null,
    foragingFind: ForagingFindArea? = null,
    foragingCellFinds: List<ForagingFindArea> = emptyList(),
    foragingFindsUnreachable: Boolean = false,
    onRetryForagingFinds: (() -> Unit)? = null,
    onShareForagingFind: (() -> Unit)? = null,
    foragingPicker: ForagingGridPickerUi? = null,
    onOpenForagingPlace: ((PlaceRef) -> Unit)? = null,
    foragingRegion: CellRegionLookup? = null,
    mushroomPickingBans: Boolean = true,
    onOpenMushroomPickingBans: () -> Unit = {},
    foragingNow: Instant? = null,
    foragingCredits: List<AttributionLink> = emptyList(),
    onCloseForagingCell: () -> Unit = {},
    emissionZone: MapEmissionZoneDetail? = null,
    onCloseEmissionZone: () -> Unit = {},
    theme: MapThemeUi? = null,
    imageryNote: String? = null,
    layerNotice: MapNotice.LayerStatus? = null,
    onTapLayerNotice: (MapNotice.LayerStatus) -> Unit = {},
    onDismissLayerNotice: (MapNotice.LayerStatus) -> Unit = {},
    mapModifier: Modifier = Modifier,
    showMapLabel: Boolean = true,
) {
    MapScreen(
        attribution = attribution,
        mapUnavailable = mapUnavailable,
        onRetryMap = onRetryMap,
        onMyLocation = onMyLocation,
        onOpenYou = onOpenYou,
        modifier = modifier,
        you = you,
        updateReady = updateReady,
        missing = missing,
        snackbarHostState = snackbarHostState,
        track = track,
        collection = collection,
        search = search,
        placePage = placePage,
        transitRoute = transitRoute,
        areaPicker = areaPicker,
        onUncoveredMap = onUncoveredMap,
        onSheetAtTop = onSheetAtTop,
        onCardCover = onCardCover,
        guidance = guidance,
        plannedAlongSearch = plannedAlongSearch,
        layers = layers,
        startSearch = startSearch,
        routePickPrompt = routePickPrompt,
        mapData = mapData,
        controls = controls,
        chrome = chrome,
        regions = regions,
        mapDataShown = mapDataShown,
        update = update,
        onTryAgain = onTryAgain,
        retrying = retrying,
        pinakesFallback = pinakesFallback,
        foragingCell = foragingCell,
        foragingForest = foragingForest,
        foragingForestSummary = foragingForestSummary,
        foragingFind = foragingFind,
        foragingCellFinds = foragingCellFinds,
        foragingFindsUnreachable = foragingFindsUnreachable,
        onRetryForagingFinds = onRetryForagingFinds,
        onShareForagingFind = onShareForagingFind,
        foragingPicker = foragingPicker,
        onOpenForagingPlace = onOpenForagingPlace,
        foragingRegion = foragingRegion,
        mushroomPickingBans = mushroomPickingBans,
        onOpenMushroomPickingBans = onOpenMushroomPickingBans,
        foragingNow = foragingNow,
        foragingCredits = foragingCredits,
        onCloseForagingCell = onCloseForagingCell,
        emissionZone = emissionZone,
        onCloseEmissionZone = onCloseEmissionZone,
        theme = theme,
        imageryNote = imageryNote,
        layerNotice = layerNotice,
        onTapLayerNotice = onTapLayerNotice,
        onDismissLayerNotice = onDismissLayerNotice,
    ) { PlaceholderMapBox(modifier = mapModifier, showLabel = showMapLabel) }
}
