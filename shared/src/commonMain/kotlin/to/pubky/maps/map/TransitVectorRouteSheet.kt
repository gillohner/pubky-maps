package to.pubky.maps.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.key
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import to.pubky.maps.place.PlaceRef
import to.pubky.maps.routing.TrackSegment
import to.pubky.maps.routing.TransitBadgeTitleRow
import to.pubky.maps.routing.TransitLegMode
import to.pubky.maps.routing.TransitLineColorBadge
import to.pubky.maps.routing.TransitTimelineTrack
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.MapSheet
import to.pubky.maps.ui.SheetHeights
import to.pubky.maps.ui.SheetStop
import to.pubky.maps.ui.SidePanel
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.isAppDark
import to.pubky.maps.ui.numberedFact

/**
 * Builds the [PlacePageSlot] shown when the user taps a public transport line on the map: header
 * with line badge, ends (`from → to`) and operator/stop-count summary, corridor switcher, and a
 * box-free timeline of stops along the line (tapping focuses on the map or opens the stop's place
 * page with Departures).
 */
@Composable
fun transitVectorRouteSlot(
    route: TappedTransitRoute,
    details: TransitVectorRouteDetails?,
    focusedStop: to.pubky.maps.links.GeoPoint?,
    onSelectCorridorRoute: (CorridorTransitRoute) -> Unit,
    onFocusStop: (TransitVectorStop) -> Unit,
    onOpenStop: (PlaceRef) -> Unit = {},
    onOpenOsmRelation: (Long) -> Unit,
    onRetryStops: (() -> Unit)? = null,
    onClose: () -> Unit,
    stop: SheetStop,
    onStopChange: (SheetStop) -> Unit,
    onSelectStop: ((TransitVectorStop) -> Unit)? = null,
): PlacePageSlot {
    val title = routeTitleOf(route)
    val scroll = key(route.relId) { rememberScrollState(0) }
    return PlacePageSlot(
        shows = route.relId,
        full = stop == SheetStop.Full,
        sheet = { frame ->
            MapSheet(
                stop = stop,
                onStopChange = onStopChange,
                paneTitle = title,
                topSpace = frame.topSpace,
                bottomInset = frame.bottomInset,
                heights = SheetHeights.Three,
                scrollState = scroll,
                onClosed = onClose,
                sheetModifier = frame.sheetModifier,
                above = frame.above,
                ride = frame.ride,
                snackbars = frame.snackbars,
                snackbarSpace = frame.snackbarSpace,
                onMapBottom = frame.onMapBottom,
                header = {
                    TransitVectorRouteHeader(
                        route = route,
                        onBack = null,
                        onClose = null,
                    )
                },
                body = {
                    TransitVectorRouteBody(
                        route = route,
                        details = details,
                        focusedStop = focusedStop,
                        onSelectCorridorRoute = onSelectCorridorRoute,
                        onFocusStop = onFocusStop,
                        onOpenStop = onOpenStop,
                        onOpenOsmRelation = onOpenOsmRelation,
                        onRetryStops = onRetryStops,
                        onSelectStop = onSelectStop,
                    )
                },
            )
        },
        panel = { modifier ->
            SidePanel(
                title = title,
                modifier = modifier,
                scrollState = scroll,
                header = {
                    TransitVectorRouteHeader(
                        route = route,
                        onBack = null,
                        onClose = onClose,
                        modifier = Modifier.padding(top = Space.sm),
                    )
                },
            ) {
                TransitVectorRouteBody(
                    route = route,
                    details = details,
                    focusedStop = focusedStop,
                    onSelectCorridorRoute = onSelectCorridorRoute,
                    onFocusStop = onFocusStop,
                    onOpenStop = onOpenStop,
                    onOpenOsmRelation = onOpenOsmRelation,
                    onRetryStops = onRetryStops,
                    onSelectStop = onSelectStop,
                )
            }
        },
    )
}

internal fun routeTitleOf(route: TappedTransitRoute): String =
    routeEndpointsOf(route) ?: route.name?.takeIf { it.isNotBlank() } ?: "${transitModeTitle(route.modeRaw)} ${route.ref}"

internal fun routeEndpointsOf(route: TappedTransitRoute): String? {
    val from = route.from?.takeIf { it.isNotBlank() }
    val to = route.to?.takeIf { it.isNotBlank() }
    return when {
        from != null && to != null -> "$from → $to"
        to != null -> "→ $to"
        from != null -> "From $from"
        else -> null
    }
}

internal fun uniqueCorridorRoutes(route: TappedTransitRoute): List<CorridorTransitRoute> {
    val seen = LinkedHashMap<String, CorridorTransitRoute>()
    for (entry in route.corridorRoutes) {
        if (badgeLabelOf(route.mode, entry.ref).isEmpty()) continue
        val key = entry.ref.trim().lowercase()
        val existing = seen[key]
        if (existing == null || entry.relId == route.relId) {
            seen[key] = entry
        }
    }
    return seen.values.toList()
}

private fun badgeLabelOf(
    mode: TransitLegMode,
    ref: String,
): String = if (mode == TransitLegMode.Ferry && ref.all(Char::isDigit)) "" else ref

private fun badgeLabelOf(route: TappedTransitRoute): String = badgeLabelOf(route.mode, route.ref)

@Composable
fun TransitVectorRouteHeader(
    route: TappedTransitRoute,
    onBack: (() -> Unit)?,
    onClose: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    val color = transitVectorColor(route.mode, route.colourHex, dark = false)
    val title = routeTitleOf(route)
    Row(
        modifier.fillMaxWidth().padding(start = Space.xs, end = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (onBack != null) {
            IconButton(onClick = onBack) {
                Icon(AppIcons.ArrowBack, contentDescription = "Back")
            }
        } else {
            Spacer(Modifier.width(Space.md))
        }
        TransitBadgeTitleRow(
            badge = {
                TransitLineColorBadge(
                    mode = route.mode,
                    label = badgeLabelOf(route),
                    color = color,
                )
            },
            title = {
                Text(
                    title,
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            },
            modifier = Modifier.weight(1f).padding(vertical = Space.xs),
        )
        if (onClose != null) {
            IconButton(onClick = onClose) {
                Icon(AppIcons.Close, contentDescription = "Close")
            }
        } else {
            Spacer(Modifier.width(Space.md))
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun TransitVectorRouteBody(
    route: TappedTransitRoute,
    details: TransitVectorRouteDetails?,
    focusedStop: to.pubky.maps.links.GeoPoint?,
    onSelectCorridorRoute: (CorridorTransitRoute) -> Unit,
    onFocusStop: (TransitVectorStop) -> Unit,
    onOpenStop: (PlaceRef) -> Unit = {},
    onOpenOsmRelation: (Long) -> Unit,
    modifier: Modifier = Modifier,
    onRetryStops: (() -> Unit)? = null,
    onSelectStop: ((TransitVectorStop) -> Unit)? = null,
) {
    val lineColor = transitVectorColor(route.mode, route.colourHex, dark = isAppDark)
    val stops = details?.stops.orEmpty()
    val stopCountLabel =
        if (details?.stopsStatus == TransitRouteStopsStatus.Loaded) {
            when (stops.size) {
                0 -> null
                1 -> if (details.allLineStops) "1 stop" else "1 stop in view"
                else -> if (details.allLineStops) "${stops.size} stops" else "${stops.size} stops in view"
            }?.let(::numberedFact)
        } else {
            null
        }
    val operatorText = (details?.operatorName ?: route.operatorName)?.takeIf { it.isNotBlank() }
    val summary = factsLine(operatorText, stopCountLabel)
    val corridorChips = uniqueCorridorRoutes(route)
    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        if (corridorChips.size > 1) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Space.xs),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                corridorChips.forEach { entry ->
                    val isSelected = entry.relId == route.relId
                    val entryColor = transitVectorColor(route.mode, entry.colourHex, dark = false)
                    Box(
                        Modifier
                            .heightIn(min = TouchTarget)
                            .widthIn(min = TouchTarget)
                            .clip(MaterialTheme.shapes.small)
                            .alpha(if (isSelected) 1f else 0.72f)
                            .semantics { selected = isSelected }
                            .clickable(
                                enabled = !isSelected,
                                role = Role.Button,
                                onClickLabel = "Show line ${entry.ref}",
                                onClick = { onSelectCorridorRoute(entry) },
                            ).padding(vertical = 2.dp),
                        contentAlignment = Alignment.Center,
                    ) {
                        TransitLineColorBadge(
                            mode = route.mode,
                            label = entry.ref,
                            color = entryColor,
                        )
                    }
                }
            }
        }
        if (summary.isNotEmpty()) {
            Text(
                summary,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        when {
            details == null || details.stopsStatus == TransitRouteStopsStatus.Loading -> {
                Text(
                    "Loading stops…",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            details.stopsStatus == TransitRouteStopsStatus.Failed -> {
                Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                    Text(
                        "Stops could not be loaded.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    if (onRetryStops != null) {
                        Box(
                            Modifier
                                .heightIn(min = TouchTarget)
                                .widthIn(min = TouchTarget)
                                .clip(MaterialTheme.shapes.small)
                                .clickable(
                                    role = Role.Button,
                                    onClickLabel = "Try again",
                                    onClick = onRetryStops,
                                ).padding(vertical = Space.xs),
                            contentAlignment = Alignment.CenterStart,
                        ) {
                            Text(
                                "Try again",
                                style = MaterialTheme.typography.labelLarge,
                                color = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                }
            }

            details.stopsStatus == TransitRouteStopsStatus.Offline -> {
                Text(
                    "Stops need a connection.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            stops.isEmpty() -> {
                Text(
                    if (details.allLineStops) "No stops listed for this line." else "Zoom in to load stops along this line.",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }

            else -> {
                Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
                    stops.forEachIndexed { idx, stop ->
                        val isMajor = idx == 0 || idx == stops.lastIndex
                        val focused = stop.point == focusedStop
                        Row(
                            Modifier.fillMaxWidth().height(IntrinsicSize.Min),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            TransitTimelineTrack(
                                topSegment = if (idx == 0) null else TrackSegment.Solid(lineColor),
                                bottomSegment = if (idx == stops.lastIndex) null else TrackSegment.Solid(lineColor),
                                dotColor = lineColor,
                                dotRadiusDp = if (isMajor || focused) 4.5f else 3f,
                                modifier = Modifier.testTag("transit-vector-stop-track-$idx"),
                            )
                            Row(
                                Modifier
                                    .weight(1f)
                                    .heightIn(min = TouchTarget)
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = "Open ${stop.name}",
                                        onClick = {
                                            onFocusStop(stop)
                                            onSelectStop?.invoke(stop) ?: onOpenStop(stop.toPlaceRef())
                                        },
                                    ).padding(horizontal = Space.sm, vertical = Space.xs),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.SpaceBetween,
                            ) {
                                Text(
                                    stop.name,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (isMajor || focused) FontWeight.SemiBold else FontWeight.Normal,
                                    color = if (focused) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.xs))
        Box(
            Modifier
                .heightIn(min = TouchTarget)
                .clip(MaterialTheme.shapes.small)
                .clickable(
                    role = Role.Button,
                    onClickLabel = "Open route on OpenStreetMap",
                    onClick = { onOpenOsmRelation(route.relId) },
                ).padding(vertical = Space.xs),
            contentAlignment = Alignment.CenterStart,
        ) {
            Text(
                "Open route on OpenStreetMap",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
            )
        }
        Spacer(Modifier.height(Space.md))
    }
}
