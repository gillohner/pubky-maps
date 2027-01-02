package to.pubky.maps.map

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import to.pubky.maps.config.AttributionLink
import to.pubky.maps.config.MapTheme
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.config.Service
import to.pubky.maps.place.CellRegionLookup
import to.pubky.maps.place.ForagingFindArea
import to.pubky.maps.place.ForagingForecast
import to.pubky.maps.place.ForagingForest
import to.pubky.maps.place.ForestSummary
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.search.SearchBarHeight
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.Elevation
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.MapSurfaces
import to.pubky.maps.ui.NoteWithAction
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SidePanel
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.pillShape
import kotlin.time.Clock
import kotlin.time.Instant

/**
 * An active map theme ([theme]), whether it stays [pinned] to the normal map after closing, and
 * its sheet/panel [slot] drawn over the map while open.
 */
class MapThemeUi(
    val theme: MapTheme,
    val pinned: Boolean,
    val onPinnedChange: (Boolean) -> Unit,
    val onClose: () -> Unit,
    val slot: PlacePageSlot,
)

/** Icon for [this] map theme in the bar, Search shortcuts, and Layers panel. */
internal val MapTheme.icon: ImageVector
    get() =
        when (this) {
            MapTheme.Nature -> AppIcons.Forest
        }

/**
 * Top bar shown in the search bar's place while a theme is open: **Close** returns to the normal
 * map as it was, and the pin action keeps the theme's layers on the normal map after closing.
 */
@Composable
internal fun ThemeBar(
    theme: MapThemeUi,
    offline: Boolean,
    offlineMode: Boolean,
    onOfflineClick: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.heightIn(min = SearchBarHeight).fillMaxWidth(),
        shape = pillShape(SearchBarHeight),
        color = MapSurfaces.control,
        border = MapSurfaces.edge,
        shadowElevation = Elevation.raised,
    ) {
        Row(
            Modifier.heightIn(min = SearchBarHeight),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconButton(onClick = theme.onClose) {
                Icon(AppIcons.Close, contentDescription = "Close ${theme.theme.title}")
            }
            Row(
                Modifier.weight(1f).padding(vertical = Space.xs),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Icon(
                    theme.theme.icon,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Spacer(Modifier.width(Space.sm))
                Text(
                    theme.theme.title,
                    style = MaterialTheme.typography.titleMedium,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { heading() },
                )
            }
            if (offline && onOfflineClick != null) {
                IconButton(onClick = onOfflineClick) {
                    Icon(
                        AppIcons.CloudOff,
                        contentDescription = if (offlineMode) "Offline mode is on" else "No connection",
                    )
                }
            }
            IconButton(
                onClick = { theme.onPinnedChange(!theme.pinned) },
                modifier =
                    Modifier.semantics {
                        contentDescription =
                            if (theme.pinned) "Unpin ${theme.theme.title} from map" else "Pin ${theme.theme.title} to map"
                        stateDescription = if (theme.pinned) "Pinned" else "Not pinned"
                    },
            ) {
                Icon(
                    if (theme.pinned) AppIcons.KeepFilled else AppIcons.Keep,
                    contentDescription = null,
                    tint = if (theme.pinned) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Spacer(Modifier.width(Space.xs))
        }
    }
}

/** State shown inside the Nature theme's Forecast sheet or side panel. */
data class NatureThemeUiState(
    val usable: Boolean,
    val offlineMode: Boolean,
    val zoomedOut: Boolean,
    val unreachable: Boolean,
    /** Whether the forecast is still coming; when it is not and none came, the sheet says there is none here. */
    val loading: Boolean = false,
    val centerLat: Double = 0.0,
    val forecast: ForagingForecast? = null,
    val forest: ForagingForest? = null,
    val forestSummary: ForestSummary? = null,
    val findCell: ForagingFindArea? = null,
    val cellFinds: List<ForagingFindArea> = emptyList(),
    val findsUnreachable: Boolean = false,
    val region: CellRegionLookup? = null,
    val mushroomPickingBans: Boolean = true,
    val now: Instant? = null,
    val credits: List<AttributionLink> = ServerDefaults.lists[Service.OpenMeteo].first().attribution,
    val onZoomIn: () -> Unit = {},
    val onRetry: () -> Unit = {},
    val onRetryFinds: (() -> Unit)? = null,
    val onShareFind: (() -> Unit)? = null,
    val onOpenForestPlace: ((PlaceRef) -> Unit)? = null,
    val onOpenMushroomPickingBans: () -> Unit = {},
    val onClearTappedItem: (() -> Unit)? = null,
)

/**
 * Builds the [PlacePageSlot] for the open **Nature** theme: today's Foraging forecast for the
 * tapped badge or the map's centre, with in-season species and local picking rules inside the
 * three-stop phone sheet or wide-screen side panel.
 */
@Composable
fun natureThemeSlot(
    state: NatureThemeUiState,
    stop: SheetStop,
    onStopChange: (SheetStop) -> Unit,
): PlacePageSlot {
    var openedAt by remember { mutableStateOf(state.now ?: Clock.System.now()) }
    if (state.now != null) {
        openedAt = state.now
    }
    val evaluatedAt = state.now ?: openedAt
    val display =
        rememberForagingForecastDisplay(
            forecast = state.forecast,
            forest = state.forest,
            forestSummary = state.forestSummary,
            findCell = state.findCell,
            cellFinds = state.cellFinds,
            findsUnreachable = state.findsUnreachable,
            region = state.region,
            mushroomPickingBans = state.mushroomPickingBans,
            evaluatedAt = evaluatedAt,
            centerLat = state.centerLat,
            credits = state.credits,
        )
    val scroll = rememberScrollState(0)
    val statusSummary =
        when {
            !state.usable && state.offlineMode -> "Offline mode is on · Weather forecasts need a connection"
            !state.usable -> "Weather forecasts need a connection"
            state.zoomedOut -> "Zoom in to see the forecast on the map"
            state.unreachable -> "Can't reach the foraging forecast"
            state.loading -> "Checking weather forecast…"
            else -> NO_FORECAST_HERE
        }
    return PlacePageSlot(
        shows = MapTheme.Nature,
        full = stop == SheetStop.Full,
        sheet = { frame ->
            MapSheet(
                stop = stop,
                onStopChange = onStopChange,
                paneTitle = NATURE_FORECAST_TITLE,
                topSpace = frame.topSpace,
                bottomInset = frame.bottomInset,
                heights = SheetHeights.Three,
                scrollState = scroll,
                sheetModifier = frame.sheetModifier,
                above = frame.above,
                ride = frame.ride,
                snackbars = frame.snackbars,
                snackbarSpace = frame.snackbarSpace,
                onMapBottom = frame.onMapBottom,
                header = {
                    NatureThemeHeader(
                        display = display,
                        emptyStatusSummary = statusSummary,
                        onClearTappedItem = state.onClearTappedItem,
                    )
                },
                body = {
                    NatureThemeBody(
                        state = state,
                        display = display,
                    )
                },
            )
        },
        panel = { modifier ->
            SidePanel(
                title = NATURE_FORECAST_TITLE,
                modifier = modifier,
                scrollState = scroll,
                header = {
                    NatureThemeHeader(
                        display = display,
                        emptyStatusSummary = statusSummary,
                        onClearTappedItem = state.onClearTappedItem,
                        modifier = Modifier.padding(top = Space.md),
                    )
                },
            ) {
                NatureThemeBody(
                    state = state,
                    display = display,
                )
            }
        },
    )
}

@Composable
private fun NatureThemeHeader(
    display: ForagingForecastDisplay,
    emptyStatusSummary: String,
    onClearTappedItem: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier
            .fillMaxWidth()
            .padding(horizontal = Space.xl)
            .padding(bottom = Space.sm),
    ) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (onClearTappedItem != null) {
                IconButton(onClick = onClearTappedItem) {
                    Icon(AppIcons.ArrowBack, contentDescription = "Back to area forecast")
                }
            }
            Text(
                NATURE_FORECAST_TITLE,
                style = MaterialTheme.typography.titleLarge,
                modifier = Modifier.weight(1f).semantics { heading() },
            )
        }
        Spacer(Modifier.height(Space.xs))
        if (display.titleLine.isNotEmpty()) {
            ForagingForecastTitleAndPill(
                titleLine = display.titleLine,
                subtitleLine = display.subtitleLine,
                pillText = display.pillText,
                pillBg = display.pillBg,
                pillFg = display.pillFg,
            )
        } else {
            Text(
                emptyStatusSummary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
private fun NatureThemeBody(
    state: NatureThemeUiState,
    display: ForagingForecastDisplay,
) {
    ForagingForecastBodyContent(
        display = display,
        mushroomPickingBans = state.mushroomPickingBans,
        onRetryFinds = state.onRetryFinds,
        onShareFind = state.onShareFind,
        onOpenForestPlace = state.onOpenForestPlace,
        onOpenMushroomPickingBans = state.onOpenMushroomPickingBans,
        showHeaderTitleAndSubtitle = false,
        emptyStatusBlock = {
            when {
                !state.usable -> {
                    Text(
                        if (state.offlineMode) {
                            "Offline mode is on. Turn it off to load weather forecasts."
                        } else {
                            "Weather forecasts need a connection."
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                state.zoomedOut -> {
                    NoteWithAction(
                        note = {
                            Text(
                                "Zoom in to see the weather forecast on the map.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.padding(end = Space.sm),
                            )
                        },
                        action = {
                            OutlinedButton(onClick = state.onZoomIn) {
                                Text("Zoom in")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                state.unreachable -> {
                    NoteWithAction(
                        note = {
                            Text(
                                "Can't reach the foraging forecast.",
                                style = MaterialTheme.typography.bodyMedium,
                                color = MaterialTheme.colorScheme.error,
                                modifier = Modifier.padding(end = Space.sm),
                            )
                        },
                        action = {
                            OutlinedButton(onClick = state.onRetry) {
                                Text("Try again")
                            }
                        },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                state.loading -> {
                    Text(
                        "Checking weather and forest data…",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }

                else -> {
                    Text(
                        "No weather forecast for this spot. Move the map to see another one.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        },
    )
}

internal const val NATURE_FORECAST_TITLE = "Foraging forecast"

internal const val NO_FORECAST_HERE = "No forecast here"
