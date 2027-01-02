package to.pubky.maps.routing

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.datetime.DatePeriod
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.LocalTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import kotlinx.datetime.toInstant
import kotlinx.datetime.toLocalDateTime
import to.pubky.maps.config.DeparturesApi
import to.pubky.maps.config.DistanceUnit
import to.pubky.maps.config.ServerDefaults
import to.pubky.maps.place.DepartureRunState
import to.pubky.maps.search.formatDistance
import to.pubky.maps.ui.AppDropdownMenu
import to.pubky.maps.ui.AppIcons
import to.pubky.maps.ui.FACT_SEPARATOR
import to.pubky.maps.ui.LabelIcon
import to.pubky.maps.ui.LinkLabelText
import to.pubky.maps.ui.SkeletonBar
import to.pubky.maps.ui.Space
import to.pubky.maps.ui.TextIcon
import to.pubky.maps.ui.TouchTarget
import to.pubky.maps.ui.currentDistanceUnit
import to.pubky.maps.ui.factsLine
import to.pubky.maps.ui.isAppDark
import to.pubky.maps.ui.numberedFact
import to.pubky.maps.ui.pillShape
import to.pubky.maps.ui.rememberSafeLinkOpener
import to.pubky.maps.ui.unbrokenFact
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant

/** Icon for a transit leg mode. */
internal val TransitLegMode.icon: ImageVector
    get() =
        when (this) {
            TransitLegMode.Walk -> AppIcons.Walk
            TransitLegMode.Rail, TransitLegMode.HighSpeedRail, TransitLegMode.RegionalRail -> AppIcons.Train
            TransitLegMode.Subway -> AppIcons.Subway
            TransitLegMode.Tram -> AppIcons.Tram
            TransitLegMode.Bus -> AppIcons.Bus
            TransitLegMode.Ferry -> AppIcons.Ferry
            TransitLegMode.CableCar, TransitLegMode.Other -> AppIcons.Train
        }

/** Summary label for the active [TransitTimeChoice] (e.g. `"Depart now"`, `"Arrive Today 16:51"`). */
internal fun transitTimeLabel(
    choice: TransitTimeChoice,
    now: Instant,
    zone: TimeZone,
): String {
    val at = choice.at
    val prefix = if (choice.mode == TransitTimeMode.ArriveBy) "Arrive" else "Depart"
    if (at == null) return "$prefix now"
    return "$prefix ${formatTransitTimeChoiceClock(at, zone, now)}"
}

/** Human-readable change count (`"Direct"`, `"1 change"`, `"2 changes"`). */
internal fun transitChangesText(transfers: Int): String =
    when {
        transfers <= 0 -> "Direct"
        transfers == 1 -> "1 change"
        else -> "$transfers changes"
    }

/** Spoken occupancy label for TalkBack on a train leg and on trip cards when occupancy is medium or high. */
internal fun occupancySpokenText(occupancy: TransitOccupancy): String {
    fun word(v: Int?): String? =
        when (v) {
            1 -> "low"
            2 -> "medium"
            3 -> "high"
            else -> null
        }
    val parts =
        listOfNotNull(
            word(occupancy.firstClass)?.let { "1st class $it" },
            word(occupancy.secondClass)?.let { "2nd class $it" },
        )
    return if (parts.isEmpty()) "Occupancy" else "Occupancy: ${parts.joinToString(", ")}"
}

/** Small people icon for medium or high occupancy, tinted error when high, with optional spoken label. */
@Composable
private fun TransitOccupancyIcon(
    occupancy: TransitOccupancy,
    modifier: Modifier = Modifier,
    contentDescription: String? = occupancySpokenText(occupancy),
) {
    val high = occupancy.firstClass == 3 || occupancy.secondClass == 3
    TextIcon(
        AppIcons.Group,
        contentDescription = contentDescription,
        size = 16.sp,
        modifier = modifier,
        tint = if (high) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant,
    )
}

/**
 * Keeps `"→ <headsign>"` placing its arrow beside the line badge in RTL rather than on the far left.
 */
@Composable
private fun headsignStyle(base: TextStyle): TextStyle =
    if (LocalLayoutDirection.current == LayoutDirection.Rtl) base.copy(textDirection = TextDirection.Rtl) else base

/**
 * Header shown in the phone sheet's `Lowest` stop for public transport: a horizontal pager over
 * the found trips so swiping left or right switches the preview on the map, plus page dots, the
 * Depart at / Arrive by button, and More.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun TransitPreviewPager(
    found: RouteStatus.TransitFound,
    ui: DirectionsUi,
    now: Instant,
    modifier: Modifier = Modifier,
) {
    val trips = found.plan.itineraries
    if (trips.isEmpty()) return
    val pagerState =
        rememberPagerState(
            initialPage = found.selectedIndex.coerceIn(0, trips.lastIndex),
            pageCount = { trips.size },
        )
    val currentFound by rememberUpdatedState(found)
    val currentUi by rememberUpdatedState(ui)
    LaunchedEffect(found.selectedIndex, trips.size) {
        val target = found.selectedIndex.coerceIn(0, trips.lastIndex)
        if (pagerState.currentPage != target) {
            pagerState.animateScrollToPage(target)
        }
    }
    LaunchedEffect(pagerState) {
        snapshotFlow { pagerState.settledPage }
            .distinctUntilChanged()
            .collect { page ->
                val latest = currentFound
                if (page in latest.plan.itineraries.indices && page != latest.selectedIndex) {
                    currentUi.onSelectTransitTrip(page)
                }
            }
    }
    var showTimeDialog by remember { mutableStateOf(false) }
    val zone = resolveTransitZone(trips.getOrNull(found.selectedIndex)?.timeZoneId)
    val explicitTime = ui.directions.transitTime.at != null

    Column(modifier.fillMaxWidth()) {
        HorizontalPager(
            state = pagerState,
            modifier = Modifier.fillMaxWidth(),
        ) { page ->
            val trip = trips[page]
            val spoken = transitCardDescription(trip, now, explicitTime)
            Box(
                Modifier
                    .fillMaxWidth()
                    .clickable(role = Role.Button, onClickLabel = "Open trip details") {
                        ui.onOpenTransitTrip(page)
                    }.semantics { contentDescription = spoken }
                    .padding(horizontal = Space.lg),
            ) {
                TransitTripCardContent(
                    itinerary = trip,
                    now = now,
                    compact = true,
                    explicitTime = explicitTime,
                )
            }
        }
        Row(
            Modifier
                .fillMaxWidth()
                .padding(start = Space.lg, end = Space.xs, top = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            FlowRow(
                Modifier.weight(1f),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalArrangement = Arrangement.spacedBy(Space.xs),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                TransitTimePill(
                    label = transitTimeLabel(ui.directions.transitTime, now, zone),
                    onClick = { showTimeDialog = true },
                )
                if (trips.size > 1) {
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(Space.xs),
                        verticalAlignment = Alignment.CenterVertically,
                        modifier =
                            Modifier
                                .padding(end = Space.xs)
                                .semantics { contentDescription = "Trip ${found.selectedIndex + 1} of ${trips.size}" },
                    ) {
                        val maxDots = trips.size.coerceAtMost(7)
                        for (i in 0 until maxDots) {
                            val active = i == found.selectedIndex.coerceAtMost(maxDots - 1)
                            Box(
                                Modifier
                                    .size(if (active) 7.dp else 5.dp)
                                    .clip(CircleShape)
                                    .background(
                                        if (active) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                        },
                                    ),
                            )
                        }
                    }
                }
            }
            TransitMoreMenu(ui)
        }
    }
    if (showTimeDialog) {
        TransitTimeDialog(
            choice = ui.directions.transitTime,
            now = now,
            zone = zone,
            onDismiss = { showTimeDialog = false },
            onConfirm = {
                showTimeDialog = false
                ui.onTransitTime(it)
            },
        )
    }
}

/**
 * Header shown in the phone sheet's `Half`/`Full` stops and in the tablet side panel: the
 * Depart at / Arrive by selector button, trip count, and More.
 */
@Composable
internal fun TransitTimeHeader(
    found: RouteStatus.TransitFound,
    ui: DirectionsUi,
    now: Instant,
    modifier: Modifier = Modifier,
) {
    TransitTimeControlRow(
        found = found,
        ui = ui,
        now = now,
        modifier = modifier.padding(start = Space.lg, end = Space.xs, bottom = Space.xs),
    )
}

/**
 * Depart at / Arrive by selector row kept above a transit notice (`No transit trips found`,
 * `Transit needs a connection`, or `Can't reach routing`) so the user can pick another time or
 * reset to Now without leaving Transit mode.
 */
@Composable
internal fun TransitNoticeTimeHeader(
    ui: DirectionsUi,
    now: Instant,
    modifier: Modifier = Modifier,
) {
    TransitTimeControlRow(found = null, ui = ui, now = now, modifier = modifier)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransitTimeControlRow(
    found: RouteStatus.TransitFound?,
    ui: DirectionsUi,
    now: Instant,
    modifier: Modifier = Modifier,
) {
    var showTimeDialog by remember { mutableStateOf(false) }
    val zone =
        resolveTransitZone(
            found?.selectedTrip?.timeZoneId
                ?: found
                    ?.plan
                    ?.itineraries
                    ?.firstOrNull()
                    ?.timeZoneId,
        )

    Row(
        modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        FlowRow(
            Modifier.weight(1f),
            horizontalArrangement = Arrangement.spacedBy(Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
            itemVerticalAlignment = Alignment.CenterVertically,
        ) {
            TransitTimePill(
                label = transitTimeLabel(ui.directions.transitTime, now, zone),
                onClick = { showTimeDialog = true },
            )
            if (found != null) {
                val count = found.plan.itineraries.size
                val countText = if (count == 1) "1 trip" else "$count trips"
                Text(
                    countText,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        TransitMoreMenu(ui)
    }
    if (showTimeDialog) {
        TransitTimeDialog(
            choice = ui.directions.transitTime,
            now = now,
            zone = zone,
            onDismiss = { showTimeDialog = false },
            onConfirm = {
                showTimeDialog = false
                ui.onTransitTime(it)
            },
        )
    }
}

@Composable
private fun TransitTimePill(
    label: String,
    onClick: () -> Unit,
) {
    Surface(
        onClick = onClick,
        shape = pillShape(TouchTarget),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
    ) {
        Row(
            Modifier.heightIn(min = 36.dp).padding(horizontal = Space.md, vertical = Space.xs),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            LabelIcon(AppIcons.Schedule)
            Text(
                label,
                style = MaterialTheme.typography.labelLarge,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f, fill = false),
            )
            LabelIcon(AppIcons.ExpandMore)
        }
    }
}

@Composable
private fun TransitMoreMenu(ui: DirectionsUi) {
    if (ui.onOpenMapData == null && ui.onReportMapError == null) return
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }) {
            Icon(AppIcons.MoreVert, contentDescription = "More")
        }
        AppDropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            ui.onOpenMapData?.let { openMapData ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text("Map data") },
                    onClick = {
                        open = false
                        openMapData()
                    },
                )
            }
            ui.onReportMapError?.let { report ->
                androidx.compose.material3.DropdownMenuItem(
                    text = { Text("Report a map error") },
                    onClick = {
                        open = false
                        report()
                    },
                )
            }
        }
    }
}

/**
 * Scrollable list of public transport trips (SBB layout): Earlier button, trip cards with big times,
 * duration, changes, coloured line badges, platform, delay in red, occupancy and walk to stop,
 * Later button, and Transitous sources attribution.
 */
@Composable
internal fun TransitTripList(
    found: RouteStatus.TransitFound,
    now: Instant,
    onSelectTrip: (Int) -> Unit,
    onEarlier: () -> Unit,
    onLater: () -> Unit,
    modifier: Modifier = Modifier,
    onOpenTrip: (Int) -> Unit = {},
    explicitTime: Boolean = false,
) {
    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        if (found.plan.previousCursor != null) {
            TextButton(
                onClick = onEarlier,
                enabled = !found.loadingEarlier,
                modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
            ) {
                LabelIcon(AppIcons.ExpandLess)
                Spacer(Modifier.width(Space.xs))
                Text(if (found.loadingEarlier) "Loading earlier…" else "Earlier")
            }
        }
        found.plan.itineraries.forEachIndexed { index, trip ->
            if (index > 0) {
                HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            }
            TransitTripCard(
                itinerary = trip,
                selected = index == found.selectedIndex,
                now = now,
                onClick = {
                    onSelectTrip(index)
                    onOpenTrip(index)
                },
                explicitTime = explicitTime,
            )
        }
        if (found.pagingError) {
            Text(
                "Couldn't load more trips",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.padding(horizontal = Space.xs),
            )
        }
        if (found.plan.nextCursor != null) {
            TextButton(
                onClick = onLater,
                enabled = !found.loadingLater,
                modifier = Modifier.fillMaxWidth().heightIn(min = TouchTarget),
            ) {
                LabelIcon(AppIcons.ExpandMore)
                Spacer(Modifier.width(Space.xs))
                Text(if (found.loadingLater) "Loading later…" else "Later")
            }
        }
        Spacer(Modifier.height(Space.xs))
        TransitAttributionFooter(enrichedBySwiss = found.plan.enrichedBySwiss)
        Spacer(Modifier.height(Space.md))
    }
}

@Composable
private fun TransitAttributionFooter(enrichedBySwiss: Boolean) {
    val openLink = rememberSafeLinkOpener()
    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
        LinkLabelText(
            ServerDefaults.transitous.label,
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
            textDecoration = TextDecoration.Underline,
            modifier =
                Modifier
                    .clickable(role = Role.Button, onClickLabel = "Open") { openLink(ServerDefaults.transitous.url) }
                    .padding(vertical = Space.xs),
        )
        if (enrichedBySwiss) {
            LinkLabelText(
                "Occupancy: opentransportdata.swiss",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
                modifier =
                    Modifier
                        .clickable(role = Role.Button, onClickLabel = "Open") {
                            openLink(ServerDefaults.opendataChTimetable.url)
                        }.padding(vertical = Space.xs),
            )
        }
    }
}

/** One box-free selectable connection row in [TransitTripList]. */
@Composable
internal fun TransitTripCard(
    itinerary: TransitItinerary,
    selected: Boolean,
    now: Instant,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    explicitTime: Boolean = false,
) {
    val container =
        if (selected) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            Color.Transparent
        }
    val spoken = transitCardDescription(itinerary, now, explicitTime)
    Surface(
        onClick = onClick,
        modifier =
            modifier
                .fillMaxWidth()
                .semantics(mergeDescendants = true) {
                    this.selected = selected
                    contentDescription = spoken
                },
        shape = MaterialTheme.shapes.medium,
        color = container,
    ) {
        Box(Modifier.padding(horizontal = Space.md, vertical = Space.md)) {
            TransitTripCardContent(itinerary = itinerary, now = now, compact = false, explicitTime = explicitTime)
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransitTripCardContent(
    itinerary: TransitItinerary,
    now: Instant,
    compact: Boolean,
    explicitTime: Boolean = false,
) {
    val zone = resolveTransitZone(itinerary.timeZoneId)
    val firstTransit = itinerary.firstTransitLeg
    val lastTransit = itinerary.transitLegs.lastOrNull()
    val (depInstant, arrInstant) = itinerary.displayEndpoints()
    val depDelay = firstTransit?.from?.computedDelayMinutes?.takeIf { it > 0 }
    val arrDelay = lastTransit?.to?.computedDelayMinutes?.takeIf { it > 0 }
    val dayLabel = transitCardDayLabel(depInstant, zone, now, explicitTime)
    val depText = formatTransitClock(depInstant, zone, reference = null)
    val arrText = formatTransitClock(arrInstant, zone, reference = depInstant)
    val errorColor = MaterialTheme.colorScheme.error
    val summaryText = factsLine(durationFact(itinerary.durationSeconds.toDouble()), unbrokenFact(transitChangesText(itinerary.transfers)))
    val largeFont = LocalDensity.current.fontScale >= 1.3f

    Column(verticalArrangement = Arrangement.spacedBy(Space.sm)) {
        if (dayLabel != null) {
            Text(
                dayLabel,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        TransitTripTimesAndSummary(
            depText = depText,
            depDelay = depDelay,
            arrText = arrText,
            arrDelay = arrDelay,
            summaryText = summaryText,
            errorColor = errorColor,
            largeFont = largeFont,
        )

        // Bar of line badges in line colours (with walk legs when meaningful).
        FlowRow(
            Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(Space.xs),
            verticalArrangement = Arrangement.spacedBy(Space.xs),
        ) {
            itinerary.legs.forEachIndexed { idx, leg ->
                if (leg.isTransit) {
                    if (idx > 0 && itinerary.legs[idx - 1].isTransit) {
                        TextIcon(
                            AppIcons.ChevronRight,
                            contentDescription = null,
                            size = 16.sp,
                            modifier = Modifier.align(Alignment.CenterVertically).testTag("transit-leg-chevron"),
                            tint = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                    TransitLineBadge(leg, Modifier.align(Alignment.CenterVertically))
                } else if (shouldShowWalkBadge(leg, idx, itinerary.legs.lastIndex)) {
                    TransitWalkBadge(leg, Modifier.align(Alignment.CenterVertically))
                }
            }
        }

        // Boarding stop, platform, walk to stop, medium/high occupancy icon, cancellation, tight change.
        val platform = firstTransit?.from?.shownTrack
        val walk = itinerary.initialWalk?.takeIf { it.durationSeconds >= 60 || (it.distanceMeters ?: 0.0) >= 50 }
        val occupancy = itinerary.occupancy?.takeIf { it.hasMediumOrHigh }
        val boardingName = firstTransit?.from?.name?.takeIf { it.isNotBlank() && it != "START" }
        val tightTransfer =
            if (!itinerary.hasCancelledLeg && !itinerary.hasMissedConnection) {
                itineraryTransfers(itinerary).firstOrNull { it.tightConnection }
            } else {
                null
            }
        val hasMeta =
            boardingName != null ||
                platform != null ||
                walk != null ||
                occupancy != null ||
                itinerary.hasCancelledLeg ||
                itinerary.hasMissedConnection ||
                tightTransfer != null
        if (hasMeta) {
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(Space.md),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
                itemVerticalAlignment = Alignment.CenterVertically,
            ) {
                if (itinerary.hasCancelledLeg) {
                    Text(
                        "Cancelled",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = errorColor,
                    )
                } else if (itinerary.hasMissedConnection) {
                    Text(
                        "Missed connection",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = errorColor,
                    )
                } else if (tightTransfer != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        TextIcon(
                            AppIcons.Warning,
                            contentDescription = null,
                            size = 14.sp,
                            modifier = Modifier.testTag("transit-tight-change-icon"),
                            tint = MaterialTheme.colorScheme.onSurface,
                        )
                        Text(
                            "Tight change",
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                        )
                    }
                }
                if (boardingName != null) {
                    val text =
                        if (platform != null) {
                            factsLine("From $boardingName", formatPlatformLabel(platform, firstTransit.mode))
                        } else {
                            "From $boardingName"
                        }
                    Text(
                        text,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = if (compact) 1 else 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                } else if (platform != null) {
                    Text(
                        formatPlatformLabel(platform, firstTransit.mode),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (walk != null) {
                    val unit = currentDistanceUnit
                    val walkLabel =
                        walk.distanceMeters
                            ?.takeIf { it >= 10.0 }
                            ?.let { "Walk ${durationFact(walk.durationSeconds.toDouble())} (${unbrokenFact(formatDistance(it, unit))})" }
                            ?: "Walk ${durationFact(walk.durationSeconds.toDouble())}"
                    Text(
                        walkLabel,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (occupancy != null) {
                    TransitOccupancyIcon(
                        occupancy,
                        modifier = Modifier.align(Alignment.CenterVertically).testTag("transit-card-occupancy"),
                        contentDescription = null,
                    )
                }
            }
        }
    }
}

private fun shouldShowWalkBadge(
    leg: TransitLeg,
    index: Int,
    lastIndex: Int,
): Boolean {
    val isEndpoint = index == 0 || index == lastIndex
    return if (isEndpoint) {
        leg.durationSeconds >= 60 || (leg.distanceMeters ?: 0.0) >= 50.0
    } else {
        leg.durationSeconds >= 120 || (leg.distanceMeters ?: 0.0) >= 120.0
    }
}

/**
 * Lays out departure time, arrival time, and [summaryText] on one row when normal font and width
 * allow the summary to sit unclipped between the two clocks; otherwise stacks departure and arrival
 * times (pointing `→` in LTR and `←` in RTL) above the full-width summary so narrow 280 dp windows
 * and 200 % fonts never truncate it.
 */
@Composable
private fun TransitTripTimesAndSummary(
    depText: String,
    depDelay: Int?,
    arrText: String,
    arrDelay: Int?,
    summaryText: String,
    errorColor: Color,
    largeFont: Boolean,
) {
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Layout(
        contents =
            listOf(
                { ClockWithDelay(depText, depDelay, errorColor) },
                {
                    Text(
                        if (isRtl) "←" else "→",
                        style = MaterialTheme.typography.titleLarge,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.clearAndSetSemantics {},
                    )
                },
                { ClockWithDelay(arrText, arrDelay, errorColor) },
                {
                    Text(
                        summaryText,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
            ),
        modifier = Modifier.fillMaxWidth(),
    ) { (depParts, arrowParts, arrParts, summaryParts), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val depPlaceable = depParts.single().measure(loose)
        val arrowPlaceable = arrowParts.single().measure(loose)
        val arrPlaceable = arrParts.single().measure(loose)
        val summaryPart = summaryParts.single()
        val gap = Space.sm.roundToPx()
        val vGap = Space.xs.roundToPx()
        val summaryIntrinsic = summaryPart.maxIntrinsicWidth(Constraints.Infinity)
        val oneRowWanted = depPlaceable.width + gap + summaryIntrinsic + gap + arrPlaceable.width
        val stackedWanted = maxOf(depPlaceable.width + gap + arrowPlaceable.width + gap + arrPlaceable.width, summaryIntrinsic)
        val wantedWidth = if (largeFont) stackedWanted else oneRowWanted
        val room = if (constraints.hasBoundedWidth) constraints.maxWidth else constraints.constrainWidth(wantedWidth)
        val singleRow = !largeFont && oneRowWanted <= room
        if (singleRow) {
            val middleRoom = (room - depPlaceable.width - arrPlaceable.width - gap * 2).coerceAtLeast(0)
            val summaryPlaceable = summaryPart.measure(Constraints(maxWidth = middleRoom))
            val rowHeight = maxOf(depPlaceable.height, arrPlaceable.height, summaryPlaceable.height)
            val height = constraints.constrainHeight(rowHeight)
            layout(room, height) {
                depPlaceable.placeRelative(0, Alignment.CenterVertically.align(depPlaceable.height, rowHeight))
                val summaryX =
                    depPlaceable.width + gap + Alignment.CenterHorizontally.align(summaryPlaceable.width, middleRoom, layoutDirection)
                summaryPlaceable.placeRelative(summaryX, Alignment.CenterVertically.align(summaryPlaceable.height, rowHeight))
                arrPlaceable.placeRelative(room - arrPlaceable.width, Alignment.CenterVertically.align(arrPlaceable.height, rowHeight))
            }
        } else {
            val flowItems = listOf(depPlaceable, arrowPlaceable, arrPlaceable)
            val rows = mutableListOf<List<androidx.compose.ui.layout.Placeable>>()
            var currentRow = mutableListOf<androidx.compose.ui.layout.Placeable>()
            var currentWidth = 0
            for (item in flowItems) {
                val needed = if (currentRow.isEmpty()) item.width else currentWidth + gap + item.width
                if (currentRow.isNotEmpty() && needed > room) {
                    rows += currentRow
                    currentRow = mutableListOf(item)
                    currentWidth = item.width
                } else {
                    currentRow += item
                    currentWidth = needed
                }
            }
            if (currentRow.isNotEmpty()) rows += currentRow
            val timesHeight =
                rows.sumOf { row -> row.maxOf { it.height } } +
                    (rows.size - 1).coerceAtLeast(0) * vGap
            val summaryMaxHeight =
                if (constraints.hasBoundedHeight) {
                    (constraints.maxHeight - timesHeight - vGap).coerceAtLeast(0)
                } else {
                    constraints.maxHeight
                }
            val summaryPlaceable =
                summaryPart.measure(
                    Constraints(minWidth = 0, maxWidth = room, minHeight = 0, maxHeight = summaryMaxHeight),
                )
            val height = constraints.constrainHeight(timesHeight + vGap + summaryPlaceable.height)
            layout(room, height) {
                var y = 0
                for (row in rows) {
                    val rowH = row.maxOf { it.height }
                    var x = 0
                    for (item in row) {
                        item.placeRelative(x, y + (rowH - item.height) / 2)
                        x += item.width + gap
                    }
                    y += rowH + vGap
                }
                summaryPlaceable.placeRelative(0, timesHeight + vGap)
            }
        }
    }
}

@Composable
private fun ClockWithDelay(
    time: String,
    delayMinutes: Int?,
    errorColor: Color,
) {
    Text(
        buildAnnotatedString {
            withStyle(SpanStyle(fontWeight = FontWeight.Bold)) { append(time) }
            if (delayMinutes != null && delayMinutes > 0) {
                withStyle(
                    SpanStyle(
                        color = errorColor,
                        fontWeight = FontWeight.Bold,
                        fontSize = MaterialTheme.typography.labelLarge.fontSize,
                    ),
                ) {
                    append("\u00A0+$delayMinutes")
                }
            }
        },
        style = MaterialTheme.typography.titleLarge,
        maxLines = 1,
    )
}

@Composable
private fun TransitLineBadge(
    leg: TransitLeg,
    modifier: Modifier = Modifier,
) = TransitLineColorBadge(
    mode = leg.mode,
    label = leg.badgeLabel,
    color = transitLegColor(leg),
    modifier = modifier,
)

@Composable
internal fun TransitLineColorBadge(
    mode: TransitLegMode,
    label: String,
    color: Color,
    modifier: Modifier = Modifier,
) {
    val (bg, fg) = transitBadgeColorsFor(color, dark = isAppDark)
    Row(
        modifier
            .background(bg, MaterialTheme.shapes.small)
            .padding(horizontal = Space.sm, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(Space.xs),
    ) {
        TextIcon(
            mode.icon,
            contentDescription = null,
            size = 14.sp,
            modifier = Modifier.testTag("transit-line-badge-icon"),
            tint = fg,
        )
        if (label.isNotEmpty()) {
            Text(
                label,
                style = MaterialTheme.typography.labelMedium,
                fontWeight = FontWeight.Bold,
                color = fg,
                maxLines = 1,
                softWrap = false,
            )
        }
    }
}

@Composable
private fun TransitWalkBadge(
    leg: TransitLeg,
    modifier: Modifier = Modifier,
) {
    val mins = (leg.durationSeconds / 60.0).toInt().coerceAtLeast(1)
    Row(
        modifier
            .background(MaterialTheme.colorScheme.surfaceContainerHighest, MaterialTheme.shapes.small)
            .padding(horizontal = 6.dp, vertical = 3.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp),
    ) {
        TextIcon(
            AppIcons.Walk,
            contentDescription = null,
            size = 14.sp,
            modifier = Modifier.testTag("transit-walk-badge-icon"),
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        Text(
            "$mins min",
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
        )
    }
}

/** TalkBack description of one transit trip card. */
internal fun transitCardDescription(
    itinerary: TransitItinerary,
    now: Instant,
    explicitTime: Boolean = false,
): String {
    val zone = resolveTransitZone(itinerary.timeZoneId)
    val first = itinerary.firstTransitLeg
    val last = itinerary.transitLegs.lastOrNull()
    val (depInstant, arrInstant) = itinerary.displayEndpoints()
    val day = transitCardDayLabel(depInstant, zone, now, explicitTime)
    val dep = formatTransitClock(depInstant, zone, if (day != null) null else now)
    val arr = formatTransitClock(arrInstant, zone, depInstant)
    val depDelay =
        first
            ?.from
            ?.computedDelayMinutes
            ?.takeIf { it > 0 }
            ?.let { "+$it minutes" }
    val arrDelay =
        last
            ?.to
            ?.computedDelayMinutes
            ?.takeIf { it > 0 }
            ?.let { "+$it minutes" }
    val lines = itinerary.transitLegs.joinToString(", ") { it.badgeLabel }
    val platform =
        first?.from?.shownTrack?.let { track ->
            spokenPlatformLabel(track, first.mode)
        }
    val occ = itinerary.occupancy?.takeIf { it.hasMediumOrHigh }?.let(::occupancySpokenText)
    val tight =
        if (!itinerary.hasCancelledLeg && !itinerary.hasMissedConnection && itinerary.hasTightConnection) {
            "Tight change"
        } else {
            null
        }
    return listOfNotNull(
        day,
        "Depart $dep",
        depDelay,
        "arrive $arr",
        arrDelay,
        durationText(itinerary.durationSeconds.toDouble()),
        transitChangesText(itinerary.transfers),
        lines.takeIf { it.isNotEmpty() },
        platform,
        occ,
        "Cancelled".takeIf { itinerary.hasCancelledLeg },
        "Missed connection".takeIf { !itinerary.hasCancelledLeg && itinerary.hasMissedConnection },
        tight,
    ).joinToString(", ")
}

/**
 * Header shown above the trip page: Back to the trip list, departure → arrival times (with
 * `"Today"` / `"Tomorrow"` when later or on another day), duration, change count, Start, and More.
 */
@Composable
internal fun TransitTripPageHeader(
    found: RouteStatus.TransitFound,
    ui: DirectionsUi,
    now: Instant,
    modifier: Modifier = Modifier,
) {
    val itinerary = found.selectedTrip ?: return
    val zone = resolveTransitZone(itinerary.timeZoneId)
    val (depInstant, arrInstant) = itinerary.displayEndpoints()
    val headerTimes =
        formatTransitHeaderTimes(
            departure = depInstant,
            arrival = arrInstant,
            zone = zone,
            now = now,
            explicitTime = ui.directions.transitTime.at != null,
        )
    val summary =
        factsLine(
            durationFact(itinerary.durationSeconds.toDouble()),
            unbrokenFact(transitChangesText(itinerary.transfers)),
        )
    val start = ui.onStart?.takeIf { ui.directions.canFollowTransit }
    val hasMore = ui.onOpenMapData != null || ui.onReportMapError != null

    Layout(
        contents =
            listOf(
                {
                    IconButton(onClick = ui.onCloseTransitTrip) {
                        Icon(AppIcons.ArrowBack, contentDescription = "Back to trips")
                    }
                },
                {
                    Text(
                        headerTimes,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                },
                {
                    Text(
                        summary,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                },
                {
                    if (start != null) {
                        Button(onClick = start) {
                            LabelIcon(AppIcons.Navigation)
                            Spacer(Modifier.width(Space.sm))
                            Text("Start")
                        }
                    }
                },
                {
                    if (hasMore) {
                        TransitMoreMenu(ui)
                    }
                },
            ),
        modifier = modifier.fillMaxWidth().padding(horizontal = Space.xs),
    ) { (backParts, titleParts, summaryParts, startParts, moreParts), constraints ->
        val zeroMin = constraints.copy(minWidth = 0, minHeight = 0)
        val back = backParts.single().measure(zeroMin)
        val more = moreParts.firstOrNull()?.measure(zeroMin)
        val startBtn = startParts.firstOrNull()?.measure(zeroMin)
        val titlePart = titleParts.single()
        val summaryPart = summaryParts.single()
        val gap = Space.sm.roundToPx()
        val sidePad = Space.md.roundToPx()
        val startGap = Space.xs.roundToPx()
        val moreWidth = more?.width ?: sidePad
        val topRowWanted =
            back.width + titlePart.maxIntrinsicWidth(Constraints.Infinity) + (startBtn?.let { it.width + gap } ?: 0) + moreWidth
        val summaryWanted = back.width + summaryPart.maxIntrinsicWidth(Constraints.Infinity) + sidePad
        val totalWidth =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                maxOf(topRowWanted, summaryWanted).coerceAtLeast(constraints.minWidth)
            }
        val topMiddle = (totalWidth - back.width - moreWidth).coerceAtLeast(0)
        val beside =
            startBtn == null ||
                titlePart.maxIntrinsicWidth(Constraints.Infinity) + gap + startBtn.width <= topMiddle
        val titleMaxWidth =
            if (beside && startBtn != null) {
                (topMiddle - startBtn.width - gap).coerceAtLeast(0)
            } else {
                topMiddle
            }
        val title = titlePart.measure(Constraints(maxWidth = titleMaxWidth))
        val topRowHeight = maxOf(back.height, title.height, more?.height ?: 0, if (beside) startBtn?.height ?: 0 else 0)
        val summaryStart = if (beside) back.width else sidePad
        val summaryPlaceable = summaryPart.measure(Constraints(maxWidth = (totalWidth - summaryStart - sidePad).coerceAtLeast(0)))
        val stackedStartY = topRowHeight + summaryPlaceable.height + startGap
        val contentHeight =
            if (beside) {
                topRowHeight + summaryPlaceable.height
            } else {
                stackedStartY + requireNotNull(startBtn).height
            }
        val totalHeight = contentHeight.coerceIn(constraints.minHeight, constraints.maxHeight)
        layout(totalWidth, totalHeight) {
            back.placeRelative(0, (topRowHeight - back.height) / 2)
            title.placeRelative(back.width, (topRowHeight - title.height) / 2)
            if (beside && startBtn != null) {
                startBtn.placeRelative(totalWidth - moreWidth - startBtn.width, (topRowHeight - startBtn.height) / 2)
            }
            more?.placeRelative(totalWidth - more.width, (topRowHeight - more.height) / 2)
            summaryPlaceable.placeRelative(summaryStart, topRowHeight)
            if (!beside) {
                requireNotNull(startBtn).placeRelative(sidePad, stackedStartY)
            }
        }
    }
}

/**
 * Header shown when viewing the full run of one train or line: Back to trip page, line badge +
 * train/line title and direction, and More.
 */
@Composable
internal fun TransitRunHeader(
    run: TransitRunState,
    ui: DirectionsUi,
    modifier: Modifier = Modifier,
) {
    val leg = (run as? TransitRunState.Found)?.run?.leg ?: run.leg
    val hasMore = ui.onOpenMapData != null || ui.onReportMapError != null
    TransitLegRunHeader(
        leg = leg,
        title = leg.lineDetailName ?: leg.headsign?.let { "→ $it" } ?: "Full run",
        headsignStyleTitle = leg.lineDetailName == null && leg.headsign != null,
        subtitle = if (leg.lineDetailName != null) leg.headsign else null,
        backDescription = "Back to trip",
        onBack = ui.onCloseTransitRun,
        modifier = modifier,
        trailing =
            if (hasMore) {
                { TransitMoreMenu(ui) }
            } else {
                null
            },
    )
}

/**
 * Places [badge] beside [title] (and optional [subtitle]) when every word of the text fits in
 * the remaining width without mid-word breaks; otherwise stacks the text full-width below [badge]
 * so narrow 280 dp windows and 200 % fonts keep line titles and headsigns readable.
 */
@Composable
internal fun TransitBadgeTitleRow(
    badge: @Composable () -> Unit,
    title: @Composable () -> Unit,
    subtitle: (@Composable () -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    Layout(
        contents = listOf(badge, title, subtitle ?: {}),
        modifier = modifier,
    ) { (badgeParts, titleParts, subParts), constraints ->
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val badgePlaceable = badgeParts.single().measure(loose)
        val titlePart = titleParts.single()
        val subPart = subParts.firstOrNull()
        val hGap = Space.sm.roundToPx()
        val vGap = Space.xs.roundToPx()
        val titleMaxIntrinsic = titlePart.maxIntrinsicWidth(Constraints.Infinity)
        val subMaxIntrinsic = subPart?.maxIntrinsicWidth(Constraints.Infinity) ?: 0
        val wantedBeside = badgePlaceable.width + hGap + maxOf(titleMaxIntrinsic, subMaxIntrinsic)
        val rowWidth =
            if (constraints.hasBoundedWidth) {
                constraints.maxWidth
            } else {
                constraints.constrainWidth(wantedBeside)
            }
        val besideWidth = (rowWidth - badgePlaceable.width - hGap).coerceAtLeast(0)
        val longestWord =
            maxOf(
                titlePart.minIntrinsicWidth(Constraints.Infinity),
                subPart?.minIntrinsicWidth(Constraints.Infinity) ?: 0,
            )
        val beside = longestWord <= besideWidth
        val textMaxWidth = if (beside) besideWidth else rowWidth
        val maxTextHeight =
            if (!beside && constraints.hasBoundedHeight) {
                (constraints.maxHeight - badgePlaceable.height - vGap).coerceAtLeast(0)
            } else {
                constraints.maxHeight
            }
        val titlePlaceable =
            titlePart.measure(
                Constraints(minWidth = 0, maxWidth = textMaxWidth, minHeight = 0, maxHeight = maxTextHeight),
            )
        val subMaxHeight =
            if (constraints.hasBoundedHeight) {
                (maxTextHeight - titlePlaceable.height).coerceAtLeast(0)
            } else {
                constraints.maxHeight
            }
        val subPlaceable =
            subPart?.measure(
                Constraints(minWidth = 0, maxWidth = textMaxWidth, minHeight = 0, maxHeight = subMaxHeight),
            )
        val textHeight = titlePlaceable.height + (subPlaceable?.height ?: 0)
        val contentHeight =
            if (beside) {
                maxOf(badgePlaceable.height, textHeight)
            } else {
                badgePlaceable.height + vGap + textHeight
            }
        val height = constraints.constrainHeight(contentHeight)
        layout(rowWidth, height) {
            if (beside) {
                badgePlaceable.placeRelative(0, Alignment.CenterVertically.align(badgePlaceable.height, height))
                val textX = badgePlaceable.width + hGap
                val textY = Alignment.CenterVertically.align(textHeight, height)
                titlePlaceable.placeRelative(textX, textY)
                subPlaceable?.placeRelative(textX, textY + titlePlaceable.height)
            } else {
                badgePlaceable.placeRelative(0, 0)
                val textY = badgePlaceable.height + vGap
                titlePlaceable.placeRelative(0, textY)
                subPlaceable?.placeRelative(0, textY + titlePlaceable.height)
            }
        }
    }
}

@Composable
private fun TransitLegRunHeader(
    leg: TransitLeg,
    title: String,
    headsignStyleTitle: Boolean,
    subtitle: String?,
    backDescription: String,
    onBack: () -> Unit,
    modifier: Modifier = Modifier,
    trailing: (@Composable () -> Unit)? = null,
) {
    val largeFont = LocalDensity.current.fontScale >= 1.3f
    val titleMaxLines = if (largeFont) 3 else 2
    Row(
        modifier.fillMaxWidth().padding(start = Space.xs, end = Space.xs),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = onBack) {
            Icon(AppIcons.ArrowBack, contentDescription = backDescription)
        }
        TransitBadgeTitleRow(
            badge = { TransitLineBadge(leg) },
            title = {
                Text(
                    title,
                    style =
                        if (headsignStyleTitle) {
                            headsignStyle(MaterialTheme.typography.titleSmall)
                        } else {
                            MaterialTheme.typography.titleSmall
                        },
                    fontWeight = FontWeight.SemiBold,
                    maxLines = titleMaxLines,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            subtitle =
                subtitle?.let { sub ->
                    {
                        Text(
                            "→ $sub",
                            style = headsignStyle(MaterialTheme.typography.bodySmall),
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = titleMaxLines,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                },
            modifier = Modifier.weight(1f).padding(vertical = Space.xs),
        )
        if (trailing != null) {
            trailing()
        } else {
            Spacer(Modifier.width(Space.md))
        }
    }
}

internal sealed interface TrackSegment {
    data class Solid(
        val color: Color,
    ) : TrackSegment

    data class Dotted(
        val color: Color,
    ) : TrackSegment
}

private val RAIL_MODES = setOf(TransitLegMode.Rail, TransitLegMode.HighSpeedRail, TransitLegMode.RegionalRail)

/** "4 min" with a no-break space, so a wrapped change line never leaves "4" over "min". */
private fun minutesFact(minutes: Int): String = "$minutes\u00A0min"

private fun tightChangeText(
    transfer: TransitTransferInfo,
    unit: DistanceUnit,
): String {
    val mins = transfer.changeMinutes?.coerceAtLeast(0)
    val dist =
        transfer.walkLeg
            ?.distanceMeters
            ?.takeIf { it >= 10.0 }
            ?.let { unbrokenFact(formatDistance(it, unit)) }
    return when {
        mins != null && dist != null -> "Tight: ${minutesFact(mins)} for $dist"
        mins != null -> "Tight: ${minutesFact(mins)} to change"
        else -> "Tight change"
    }
}

/**
 * Detailed trip page: cancellation / missed notice with one-tap next option, and one continuous
 * box-free timeline (walks as dotted lines, solid coloured transit lines, tap time/dot to focus
 * stop on map, tap stop name to open the stop, tap line row for the full run, plain-text
 * foldable intermediate stops, and tight-change warning on the transfer row).
 */
@Composable
internal fun TransitTripDetailView(
    found: RouteStatus.TransitFound,
    ui: DirectionsUi,
    now: Instant,
    modifier: Modifier = Modifier,
) {
    val itinerary = found.selectedTrip ?: return
    val transfersByToLeg =
        remember(itinerary) {
            itineraryTransfers(itinerary).associateBy { it.toLegIndex }
        }
    val transfersByFromLeg =
        remember(transfersByToLeg) {
            transfersByToLeg.values.associateBy { it.fromLegIndex }
        }
    val saferTripOption =
        remember(found.plan, found.selectedIndex, now) {
            found.plan.nextSaferOptionIndex(found.selectedIndex)?.let { idx ->
                val nextTrip = found.plan.itineraries[idx]
                val tripZone = resolveTransitZone(nextTrip.timeZoneId)
                idx to formatTransitClock(nextTrip.displayEndpoints().first, tripZone, now)
            }
        }
    val focusedPoint = ui.directions.focusedTransitStop
    val dark = isAppDark
    val walkColor = transitWalkColor(dark)
    val errorColor = MaterialTheme.colorScheme.error
    val onlyWalkLegs = itinerary.legs.none { it.isTransit }
    val firstTransitIndex = itinerary.legs.indexOfFirst { it.isTransit }
    val lastTransitIndex = itinerary.legs.indexOfLast { it.isTransit }
    val firstRailIndex = itinerary.legs.indexOfFirst { it.mode in RAIL_MODES }
    val hasInitialWalk =
        itinerary.legs.firstOrNull()?.let { !it.isTransit && (isMeaningfulWalk(it) || onlyWalkLegs) } == true
    val hasTrailingWalk =
        itinerary.legs.size > 1 && itinerary.legs.lastOrNull()?.let { !it.isTransit && isMeaningfulWalk(it) } == true

    BoxWithConstraints(modifier.fillMaxWidth()) {
        // On a narrow window at a large font the time column would leave the rows a word or two a
        // line ("Miss/ed/conn/ectio/n"): the times then go above the stop names and the rows take its width.
        val timesInline = transitTimesInline(maxWidth - Space.lg * 2, LocalDensity.current.fontScale)
        val timeColWidth = if (timesInline) 0.dp else transitTimeColWidth()
        Column(
            Modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xs),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            if (itinerary.hasCancelledLeg || itinerary.hasMissedConnection) {
                TransitDisruptionBanner(
                    found = found,
                    itinerary = itinerary,
                    now = now,
                    onSelectTrip = ui.onSelectTransitTrip,
                    onLoadLater = ui.onLaterTransit,
                )
                Spacer(Modifier.height(Space.sm))
            }

            itinerary.legs.forEachIndexed { index, leg ->
                if (!leg.isTransit) {
                    val isFirst = index == 0
                    val isLast = index == itinerary.legs.lastIndex
                    // Intermediate walk legs are rendered as part of the transfer row before the next transit leg.
                    if ((isFirst || isLast) && (isMeaningfulWalk(leg) || onlyWalkLegs)) {
                        val unit = currentDistanceUnit
                        val zone = resolveTransitZone(leg.from.timeZoneId ?: leg.to.timeZoneId)
                        val toName = leg.to.name.takeIf { it.isNotBlank() && it != "START" && it != "END" }
                        val label =
                            when {
                                toName != null -> "Walk ${walkText(leg, unit)} to $toName"
                                isLast -> "Walk ${walkText(leg, unit)} to destination"
                                else -> "Walk ${walkText(leg, unit)}"
                            }
                        val timeStamp =
                            if (isFirst) {
                                leg.from.plannedTime
                                    ?.let { formatTransitClock(it, zone, now) }
                                    .orEmpty()
                            } else {
                                leg.to.plannedArrivalTime
                                    ?.let { formatTransitClock(it, zone, now) }
                                    .orEmpty()
                            }
                        TransitTimelineWalkRow(
                            timeText = timeStamp,
                            label = label,
                            walkColor = walkColor,
                            timeColWidth = timeColWidth,
                            timesInline = timesInline,
                            topSegment = if (isLast && !isFirst) TrackSegment.Dotted(walkColor) else null,
                            bottomSegment =
                                if (isFirst &&
                                    (!onlyWalkLegs || itinerary.legs.size > 1)
                                ) {
                                    TrackSegment.Dotted(walkColor)
                                } else {
                                    null
                                },
                            trackTag = if (isFirst) "transit-track-0-walk" else "transit-track-end-walk",
                            onClick = if (leg.boundingBox() != null) ({ ui.onFocusTransitLeg(leg) }) else null,
                        )
                    }
                } else {
                    val transfer = transfersByToLeg[index]
                    if (transfer != null) {
                        val transferColor = if (transfer.missedConnection) errorColor else walkColor
                        TransitTimelineTransferRow(
                            transfer = transfer,
                            nextLeg = leg,
                            prevLeg = itinerary.legs[transfer.fromLegIndex],
                            now = now,
                            trackColor = transferColor,
                            timeColWidth = timeColWidth,
                            trackTag = "transit-track-$index-transfer",
                            saferTripOption = saferTripOption,
                            onSelectTrip = ui.onSelectTransitTrip,
                            onFocus = {
                                val walk = transfer.walkLeg
                                if (walk != null && walk.points.size >= 2) {
                                    ui.onFocusTransitLeg(walk)
                                } else {
                                    ui.onFocusTransitStop(leg.from)
                                }
                            },
                        )
                    }
                    val topAtBoarding =
                        when {
                            transfer != null -> TrackSegment.Dotted(if (transfer.missedConnection) errorColor else walkColor)
                            index == firstTransitIndex && hasInitialWalk -> TrackSegment.Dotted(walkColor)
                            else -> null
                        }
                    val outgoingTransfer = transfersByFromLeg[index]
                    val bottomAtAlighting =
                        when {
                            outgoingTransfer != null -> {
                                TrackSegment.Dotted(if (outgoingTransfer.missedConnection) errorColor else walkColor)
                            }

                            index == lastTransitIndex && hasTrailingWalk -> {
                                TrackSegment.Dotted(walkColor)
                            }

                            else -> {
                                null
                            }
                        }
                    val legOcc =
                        leg.occupancy
                            ?: itinerary.occupancy?.takeIf { index == firstRailIndex }
                    TransitLegTimeline(
                        itineraryId = itinerary.id,
                        legIndex = index,
                        leg = leg,
                        legColor = transitLegColor(leg, dark),
                        legOccupancy = legOcc,
                        timeColWidth = timeColWidth,
                        timesInline = timesInline,
                        topAtBoarding = topAtBoarding,
                        bottomAtAlighting = bottomAtAlighting,
                        now = now,
                        focusedPoint = focusedPoint,
                        onOpenRun = if (!leg.tripId.isNullOrBlank()) ({ ui.onOpenTransitLegRun(leg) }) else null,
                        onFocusLeg = { ui.onFocusTransitLeg(leg) },
                        onFocusStop = ui.onFocusTransitStop,
                        onOpenStopPlace = { stop -> ui.onOpenTransitStopPlace(stop, leg.mode) },
                    )
                }
            }

            Spacer(Modifier.height(Space.sm))
            TransitAttributionFooter(enrichedBySwiss = found.plan.enrichedBySwiss)
            Spacer(Modifier.height(Space.md))
        }
    }
}

@Composable
private fun TransitDisruptionBanner(
    found: RouteStatus.TransitFound,
    itinerary: TransitItinerary,
    now: Instant,
    onSelectTrip: (Int) -> Unit,
    onLoadLater: () -> Unit,
) {
    val nextIndex = found.plan.nextViableOptionIndex(found.selectedIndex)
    val nextTrip = nextIndex?.let { found.plan.itineraries[it] }
    val title = if (itinerary.hasCancelledLeg) "Cancelled" else "Missed connection"
    val body =
        if (itinerary.hasCancelledLeg) {
            "Part of this trip is cancelled."
        } else {
            "Your arrival is too late for the connection."
        }
    Surface(
        shape = MaterialTheme.shapes.medium,
        color = MaterialTheme.colorScheme.errorContainer,
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.padding(Space.md),
            verticalArrangement = Arrangement.spacedBy(Space.sm),
        ) {
            Text(
                title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            Text(
                body,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onErrorContainer,
            )
            if (nextIndex != null && nextTrip != null) {
                val zone = resolveTransitZone(nextTrip.timeZoneId)
                val nextDep = formatTransitClock(nextTrip.firstTransitLeg?.from?.plannedTime ?: nextTrip.startTime, zone, now)
                Button(
                    onClick = { onSelectTrip(nextIndex) },
                    colors =
                        ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.error,
                            contentColor = MaterialTheme.colorScheme.onError,
                        ),
                    modifier = Modifier.heightIn(min = TouchTarget),
                ) {
                    Text(
                        factsLine("Next option", nextDep),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            } else if (found.plan.nextCursor != null) {
                OutlinedButton(
                    onClick = onLoadLater,
                    enabled = !found.loadingLater,
                    modifier = Modifier.heightIn(min = TouchTarget),
                ) {
                    Text(if (found.loadingLater) "Loading later…" else "Load later trips")
                }
                if (found.pagingError) {
                    Text(
                        "Couldn't load more trips",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
        }
    }
}

@Composable
private fun TransitTimelineWalkRow(
    timeText: String,
    label: String,
    walkColor: Color,
    timeColWidth: Dp,
    timesInline: Boolean,
    topSegment: TrackSegment?,
    bottomSegment: TrackSegment?,
    trackTag: String,
    onClick: (() -> Unit)?,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min)
            .then(
                if (onClick != null) {
                    Modifier.clickable(role = Role.Button, onClickLabel = "Show walk on map", onClick = onClick)
                } else {
                    Modifier
                },
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val time: @Composable () -> Unit = {
            if (timeText.isNotEmpty()) {
                Text(
                    timeText,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = FontWeight.Medium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
        }
        if (!timesInline) {
            Box(
                Modifier.width(timeColWidth).padding(vertical = Space.sm),
                contentAlignment = Alignment.CenterStart,
            ) { time() }
        }
        Spacer(Modifier.width(Space.xs))
        TransitTimelineTrack(
            topSegment = topSegment,
            bottomSegment = bottomSegment,
            dotColor = walkColor,
            dotRadiusDp = 3f,
            modifier = Modifier.testTag(trackTag),
        )
        Spacer(Modifier.width(Space.sm))
        Column(
            Modifier.weight(1f).heightIn(min = TouchTarget).padding(vertical = Space.sm),
            verticalArrangement = Arrangement.Center,
        ) {
            if (timesInline) time()
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                TextIcon(
                    AppIcons.Walk,
                    contentDescription = null,
                    size = 16.sp,
                    modifier = Modifier.testTag("transit-timeline-walk-icon"),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                Text(
                    label,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.weight(1f),
                )
            }
        }
    }
}

@Composable
private fun TransitTimelineTransferRow(
    transfer: TransitTransferInfo,
    nextLeg: TransitLeg,
    prevLeg: TransitLeg,
    now: Instant,
    trackColor: Color,
    timeColWidth: Dp,
    trackTag: String,
    saferTripOption: Pair<Int, String>?,
    onSelectTrip: (Int) -> Unit,
    onFocus: () -> Unit,
) {
    val walk = transfer.walkLeg?.takeIf(::isMeaningfulWalk)
    val mins = transfer.changeMinutes
    val unit = currentDistanceUnit
    val text =
        when {
            transfer.stayOnBoard -> {
                "Stay on board"
            }

            transfer.missedConnection -> {
                val zone = resolveTransitZone(prevLeg.to.timeZoneId ?: nextLeg.from.timeZoneId)
                val arrTime = prevLeg.to.expectedArrivalTime?.let { formatTransitClock(it, zone, now) }
                val depTime = nextLeg.from.expectedTime?.let { formatTransitClock(it, zone, now) }
                val detail =
                    if (arrTime != null && depTime != null) {
                        factsLine("Missed connection", "arrives $arrTime, next leaves $depTime")
                    } else {
                        "Missed connection"
                    }
                if (walk != null) factsLine(detail, "Walk ${walkText(walk, unit)}") else detail
            }

            transfer.tightConnection -> {
                tightChangeText(transfer, unit)
            }

            walk != null && mins != null -> {
                val dist =
                    walk.distanceMeters
                        ?.takeIf { it >= 10.0 }
                        ?.let { " (${unbrokenFact(formatDistance(it, unit))})" }
                        .orEmpty()
                val walkMins = transfer.walkMinutes ?: (walk.durationSeconds / 60.0).roundToInt().coerceAtLeast(1)
                factsLine("${minutesFact(mins.coerceAtLeast(0))} change", "${minutesFact(walkMins)} walk$dist")
            }

            walk != null -> {
                "Walk ${walkText(walk, unit)}"
            }

            mins != null -> {
                "${minutesFact(mins.coerceAtLeast(0))} change"
            }

            else -> {
                "Change"
            }
        }
    val contentColor =
        when {
            transfer.missedConnection -> MaterialTheme.colorScheme.error
            transfer.tightConnection -> MaterialTheme.colorScheme.onSurface
            else -> MaterialTheme.colorScheme.onSurfaceVariant
        }
    val icon =
        when {
            transfer.stayOnBoard -> nextLeg.mode.icon
            transfer.missedConnection || transfer.tightConnection -> AppIcons.Warning
            walk != null -> AppIcons.Walk
            else -> AppIcons.Schedule
        }

    Row(
        Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Spacer(Modifier.width(timeColWidth + Space.xs))
        TransitTimelineTrack(
            topSegment = TrackSegment.Dotted(trackColor),
            bottomSegment = TrackSegment.Dotted(trackColor),
            dotColor = null,
            dotRadiusDp = 0f,
            modifier = Modifier.testTag(trackTag),
        )
        Spacer(Modifier.width(Space.sm))
        Column(
            Modifier.weight(1f).padding(vertical = Space.xs),
            verticalArrangement = Arrangement.spacedBy(0.dp),
        ) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .heightIn(min = TouchTarget)
                    .clip(MaterialTheme.shapes.small)
                    .clickable(role = Role.Button, onClickLabel = "Show transfer on map", onClick = onFocus)
                    .padding(vertical = Space.xs),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(Space.sm),
            ) {
                TextIcon(
                    icon,
                    contentDescription = null,
                    size = 16.sp,
                    modifier = Modifier.testTag("transit-timeline-transfer-icon"),
                    tint = contentColor,
                )
                Text(
                    text,
                    style = MaterialTheme.typography.bodySmall,
                    fontWeight = if (transfer.missedConnection || transfer.tightConnection) FontWeight.SemiBold else FontWeight.Medium,
                    color = contentColor,
                    modifier = Modifier.weight(1f),
                )
            }
            if (transfer.tightConnection && saferTripOption != null) {
                TextButton(
                    onClick = { onSelectTrip(saferTripOption.first) },
                    contentPadding = PaddingValues(horizontal = Space.xs, vertical = Space.xs),
                    modifier = Modifier.heightIn(min = TouchTarget),
                ) {
                    Text(
                        factsLine("Next safer trip", saferTripOption.second),
                        style = MaterialTheme.typography.labelLarge,
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TransitLegTimeline(
    itineraryId: String,
    legIndex: Int,
    leg: TransitLeg,
    legColor: Color,
    legOccupancy: TransitOccupancy?,
    timeColWidth: Dp,
    timesInline: Boolean,
    topAtBoarding: TrackSegment?,
    bottomAtAlighting: TrackSegment?,
    now: Instant,
    focusedPoint: to.pubky.maps.links.GeoPoint?,
    onOpenRun: (() -> Unit)?,
    onFocusLeg: () -> Unit,
    onFocusStop: (TransitStopPoint) -> Unit,
    onOpenStopPlace: (TransitStopPoint) -> Unit,
) {
    val zone = resolveTransitZone(leg.from.timeZoneId ?: leg.to.timeZoneId)
    var stopsExpanded by rememberSaveable(itineraryId, legIndex) { mutableStateOf(false) }
    val errorColor = MaterialTheme.colorScheme.error
    val solid = TrackSegment.Solid(legColor)

    // Boarding stop
    TransitTimelineStopRow(
        stop = leg.from,
        mode = leg.mode,
        zone = zone,
        now = now,
        legColor = legColor,
        timeColWidth = timeColWidth,
        timesInline = timesInline,
        topSegment = topAtBoarding,
        bottomSegment = solid,
        isMajor = true,
        focused = leg.from.point != null && leg.from.point == focusedPoint,
        trackTag = "transit-track-$legIndex-from",
        onFocusStop = { onFocusStop(leg.from) },
        onOpenPlace = { onOpenStopPlace(leg.from) },
    )

    // Line badge + direction + ride duration + plain-text stops fold on the solid vertical line
    val durLabel = durationFact(leg.durationSeconds.toDouble())
    val rideText = if (leg.intermediateStops.isEmpty()) factsLine(durLabel, "Non-stop") else durLabel
    val showOccupancy = leg.mode in RAIL_MODES && legOccupancy?.hasMediumOrHigh == true
    val canFocusLeg = leg.boundingBox() != null
    val largeFont = LocalDensity.current.fontScale >= 1.3f

    Box(Modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Spacer(Modifier.width(timeColWidth + Space.xs + 16.dp + Space.sm))
            Column(Modifier.weight(1f).padding(vertical = Space.xs)) {
                val runMod =
                    Modifier
                        .fillMaxWidth()
                        .heightIn(min = TouchTarget)
                        .clip(MaterialTheme.shapes.small)
                        .then(
                            if (onOpenRun != null) {
                                Modifier.clickable(
                                    role = Role.Button,
                                    onClickLabel = "Show full run of ${leg.badgeLabel}",
                                    onClick = onOpenRun,
                                )
                            } else {
                                Modifier
                            },
                        ).padding(vertical = Space.xs)
                Box(runMod, contentAlignment = Alignment.CenterStart) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(Space.sm),
                        verticalArrangement = Arrangement.spacedBy(Space.xs),
                    ) {
                        TransitLineBadge(leg, Modifier.align(Alignment.CenterVertically))
                        leg.lineDetailName?.let { detail ->
                            Text(
                                detail,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.SemiBold,
                                color = if (onOpenRun != null) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                        leg.headsign?.let { dir ->
                            Text(
                                "→ $dir",
                                style = headsignStyle(MaterialTheme.typography.bodyMedium),
                                fontWeight = FontWeight.Medium,
                                color = MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                        if (showOccupancy) {
                            TransitOccupancyIcon(legOccupancy, Modifier.align(Alignment.CenterVertically))
                        }
                        if (leg.cancelled) {
                            Text(
                                "Cancelled",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = errorColor,
                                modifier = Modifier.align(Alignment.CenterVertically),
                            )
                        }
                    }
                }

                val rideBox: @Composable (Modifier) -> Unit = { boxMod ->
                    Box(
                        boxMod
                            .heightIn(min = TouchTarget)
                            .clip(MaterialTheme.shapes.small)
                            .then(
                                if (canFocusLeg) {
                                    Modifier.clickable(role = Role.Button, onClickLabel = "Show leg on map", onClick = onFocusLeg)
                                } else {
                                    Modifier
                                },
                            ).padding(vertical = Space.xs),
                        contentAlignment = Alignment.CenterStart,
                    ) {
                        Text(
                            rideText,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }
                val stopsToggle: (@Composable () -> Unit)? =
                    if (leg.intermediateStops.isNotEmpty()) {
                        {
                            val stopCount = leg.intermediateStops.size
                            val stopsLabel = if (stopCount == 1) "1 stop" else "$stopCount stops"
                            Row(
                                Modifier
                                    .heightIn(min = TouchTarget)
                                    .clip(MaterialTheme.shapes.small)
                                    .clickable(
                                        role = Role.Button,
                                        onClickLabel = if (stopsExpanded) "Hide stops" else "Show stops",
                                        onClick = { stopsExpanded = !stopsExpanded },
                                    ).padding(horizontal = Space.xs, vertical = Space.xs),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    stopsLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                                TextIcon(
                                    if (stopsExpanded) AppIcons.ExpandLess else AppIcons.ExpandMore,
                                    contentDescription = null,
                                    size = 16.sp,
                                    modifier = Modifier.testTag("transit-stops-toggle-icon"),
                                    tint = MaterialTheme.colorScheme.primary,
                                )
                            }
                        }
                    } else {
                        null
                    }
                if (largeFont) {
                    Column(verticalArrangement = Arrangement.spacedBy(Space.xs)) {
                        rideBox(Modifier)
                        stopsToggle?.invoke()
                    }
                } else {
                    Row(
                        Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(Space.sm),
                    ) {
                        rideBox(Modifier.weight(1f))
                        stopsToggle?.invoke()
                    }
                }
            }
        }
        Box(
            Modifier.matchParentSize().padding(start = timeColWidth + Space.xs),
            contentAlignment = Alignment.CenterStart,
        ) {
            TransitTimelineTrack(
                topSegment = solid,
                bottomSegment = solid,
                dotColor = null,
                dotRadiusDp = 0f,
                modifier = Modifier.width(16.dp).fillMaxHeight().testTag("transit-track-$legIndex-ride"),
            )
        }
    }

    if (stopsExpanded) {
        leg.intermediateStops.forEachIndexed { stopIdx, stop ->
            TransitTimelineStopRow(
                stop = stop,
                mode = leg.mode,
                zone = resolveTransitZone(stop.timeZoneId ?: leg.from.timeZoneId),
                now = now,
                legColor = legColor,
                timeColWidth = timeColWidth,
                timesInline = timesInline,
                topSegment = solid,
                bottomSegment = solid,
                isMajor = false,
                focused = stop.point != null && stop.point == focusedPoint,
                trackTag = "transit-track-$legIndex-mid-$stopIdx",
                onFocusStop = { onFocusStop(stop) },
                onOpenPlace = { onOpenStopPlace(stop) },
            )
        }
    }

    // Alighting stop
    TransitTimelineStopRow(
        stop = leg.to,
        mode = leg.mode,
        zone = resolveTransitZone(leg.to.timeZoneId ?: leg.from.timeZoneId),
        now = now,
        legColor = legColor,
        timeColWidth = timeColWidth,
        timesInline = timesInline,
        topSegment = solid,
        bottomSegment = bottomAtAlighting,
        isMajor = true,
        focused = leg.to.point != null && leg.to.point == focusedPoint,
        trackTag = "transit-track-$legIndex-to",
        onFocusStop = { onFocusStop(leg.to) },
        onOpenPlace = { onOpenStopPlace(leg.to) },
        preferArrivalTime = true,
    )
}

@Composable
private fun transitTimeColWidth(): Dp = transitTimeColWidth(LocalDensity.current.fontScale)

private fun transitTimeColWidth(fontScale: Float): Dp = 54.dp * fontScale.coerceIn(1f, 1.5f)

/**
 * True when, beside the time column and the line, a trip's rows would have less than about the width of
 * "connection" at this font size ([contentWidth] is the timeline's width): then the times go above the
 * stop names: below a window of about 330 dp at 200 % font, 285 dp at 150 % and 255 dp at 130 %.
 */
internal fun transitTimesInline(
    contentWidth: Dp,
    fontScale: Float,
): Boolean = contentWidth - transitTimeColWidth(fontScale) - Space.xs - 16.dp - Space.sm < 96.dp * fontScale

/**
 * The stops of a vehicle's whole run (from a trip or a departure), laid out as a trip page's: on a narrow
 * window at a large font the times go above the names ([transitTimesInline]), so a name keeps its words.
 */
@Composable
private fun TransitRunStops(content: @Composable (timeColWidth: Dp, timesInline: Boolean) -> Unit) {
    BoxWithConstraints(Modifier.fillMaxWidth()) {
        val fontScale = LocalDensity.current.fontScale
        val timesInline = transitTimesInline(maxWidth, fontScale)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(0.dp)) {
            content(if (timesInline) 0.dp else transitTimeColWidth(fontScale), timesInline)
        }
    }
}

@Composable
private fun TransitTimelineStopRow(
    stop: TransitStopPoint,
    mode: TransitLegMode,
    zone: TimeZone,
    now: Instant,
    legColor: Color,
    timeColWidth: Dp,
    timesInline: Boolean = false,
    topSegment: TrackSegment?,
    bottomSegment: TrackSegment?,
    isMajor: Boolean,
    focused: Boolean,
    trackTag: String? = null,
    onFocusStop: () -> Unit,
    onOpenPlace: () -> Unit,
    preferArrivalTime: Boolean = false,
    muted: Boolean = false,
    roleTag: String? = null,
) {
    val errorColor = MaterialTheme.colorScheme.error
    val primaryTime = if (preferArrivalTime) stop.plannedArrivalTime else stop.plannedTime
    val timeText = primaryTime?.let { formatTransitClock(it, zone, now) } ?: ""
    val arrClock = stop.plannedArrivalTime?.let { formatTransitClock(it, zone, now) }
    val depClock = stop.plannedTime?.let { formatTransitClock(it, zone, now) }
    val dwellText =
        if (!isMajor && arrClock != null && depClock != null && arrClock != depClock) {
            // Above the name it is one line, a range that never breaks ("21:12–21:14").
            if (timesInline) "$arrClock\u2013$depClock" else "$arrClock\n$depClock"
        } else {
            timeText
        }
    val delay = stop.computedDelayMinutes?.takeIf { it > 0 }
    val track = stop.shownTrack
    val hasPoint = stop.point != null
    val dotColor = if (muted) legColor.copy(alpha = 0.35f) else legColor
    val nameColor =
        when {
            stop.cancelled -> errorColor
            muted -> MaterialTheme.colorScheme.onSurfaceVariant
            else -> MaterialTheme.colorScheme.onSurface
        }
    val rowBg =
        if (focused) {
            MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.25f)
        } else {
            Color.Transparent
        }

    val time: @Composable () -> Unit = {
        Text(
            dwellText,
            style = if (isMajor) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
            fontWeight = if (isMajor) FontWeight.Bold else FontWeight.Medium,
            color = if (muted) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        )
        if (delay != null) {
            Text(
                "+$delay",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.Bold,
                color = errorColor,
            )
        }
    }
    val focusStop =
        if (hasPoint) {
            Modifier
                .clip(MaterialTheme.shapes.small)
                .clickable(role = Role.Button, onClickLabel = "Show ${stop.name} on map", onClick = onFocusStop)
                .semantics(mergeDescendants = true) {}
        } else {
            Modifier
        }
    // Above the name when the times leave their column: its own row, the line passing beside it, and
    // the button that shows the stop on the map (the dot is that button only without a time).
    val timeRowAbove = timesInline && (dwellText.isNotEmpty() || delay != null)
    // Without a time column or a time row, the dot alone would be a 20 dp button: it takes the gap
    // after it and as much more as a finger needs, so this one name starts a little further in.
    val dotIsTheButton = timesInline && !timeRowAbove && hasPoint
    Column(Modifier.fillMaxWidth().background(rowBg)) {
        if (timeRowAbove) {
            Row(
                Modifier
                    .fillMaxWidth()
                    .height(IntrinsicSize.Min)
                    .then(focusStop),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Spacer(Modifier.width(Space.xs))
                TransitTimelineTrack(topSegment = topSegment, bottomSegment = topSegment, dotColor = null, dotRadiusDp = 0f)
                Spacer(Modifier.width(Space.sm))
                Row(
                    Modifier.weight(1f).heightIn(min = TouchTarget).padding(vertical = Space.xs),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(Space.xs),
                ) { time() }
            }
        }
        // Never put vertical padding on the row/container holding TransitTimelineTrack, so its Canvas
        // spans 100% of the row height and meets neighbouring rows without breaking the vertical line.
        Row(
            Modifier
                .fillMaxWidth()
                .height(IntrinsicSize.Min),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                Modifier
                    .fillMaxHeight()
                    .then(if (dotIsTheButton) Modifier.width(TouchTarget) else Modifier)
                    .then(if (timeRowAbove) Modifier else focusStop),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (!timesInline) {
                    Column(
                        Modifier.width(timeColWidth).padding(vertical = Space.xs),
                        horizontalAlignment = Alignment.Start,
                    ) { time() }
                }
                Spacer(Modifier.width(Space.xs))
                TransitTimelineTrack(
                    topSegment = topSegment,
                    bottomSegment = bottomSegment,
                    dotColor = dotColor,
                    dotRadiusDp = if (isMajor) 5f else 3.2f,
                    modifier = if (trackTag != null) Modifier.testTag(trackTag) else Modifier,
                )
            }
            if (!dotIsTheButton) Spacer(Modifier.width(Space.sm))
            Column(
                Modifier
                    .weight(1f)
                    .heightIn(min = TouchTarget)
                    .then(
                        if (hasPoint) {
                            Modifier
                                .clip(MaterialTheme.shapes.small)
                                .clickable(role = Role.Button, onClickLabel = "Open ${stop.name}", onClick = onOpenPlace)
                                .semantics(mergeDescendants = true) {}
                        } else {
                            Modifier
                        },
                    ).padding(vertical = Space.xs),
                verticalArrangement = Arrangement.Center,
            ) {
                Text(
                    stop.name,
                    style = if (isMajor) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodySmall,
                    fontWeight = if (isMajor) FontWeight.SemiBold else FontWeight.Normal,
                    color = nameColor,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                val subParts =
                    buildList {
                        roleTag?.let(::add)
                        if (stop.cancelled) {
                            add("Cancelled")
                        } else if (track != null) {
                            val label = formatPlatformLabel(track, mode)
                            val plat =
                                if (stop.platformChanged && stop.scheduledTrack != null) {
                                    "$label (was ${stop.scheduledTrack})"
                                } else {
                                    label
                                }
                            add(plat)
                        }
                    }
                if (subParts.isNotEmpty()) {
                    Text(
                        subParts.joinToString(FACT_SEPARATOR),
                        style = MaterialTheme.typography.bodySmall,
                        color = if (stop.cancelled || stop.platformChanged) errorColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            }
        }
    }
}

@Composable
internal fun TransitTimelineTrack(
    topSegment: TrackSegment?,
    bottomSegment: TrackSegment?,
    dotColor: Color?,
    dotRadiusDp: Float,
    modifier: Modifier = Modifier,
) {
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerLow
    Canvas(modifier.width(16.dp).fillMaxHeight()) {
        val cx = size.width / 2f
        val cy = size.height / 2f
        val stroke = 3.dp.toPx()
        val dotEffect = PathEffect.dashPathEffect(floatArrayOf(1.dp.toPx(), 6.dp.toPx()), phase = 0f)
        when (topSegment) {
            is TrackSegment.Solid -> {
                drawLine(color = topSegment.color, start = Offset(cx, 0f), end = Offset(cx, cy), strokeWidth = stroke)
            }

            is TrackSegment.Dotted -> {
                drawLine(
                    color = topSegment.color,
                    start = Offset(cx, 0f),
                    end = Offset(cx, cy),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                    pathEffect = dotEffect,
                )
            }

            null -> {}
        }
        when (bottomSegment) {
            is TrackSegment.Solid -> {
                drawLine(color = bottomSegment.color, start = Offset(cx, cy), end = Offset(cx, size.height), strokeWidth = stroke)
            }

            is TrackSegment.Dotted -> {
                drawLine(
                    color = bottomSegment.color,
                    start = Offset(cx, cy),
                    end = Offset(cx, size.height),
                    strokeWidth = stroke,
                    cap = StrokeCap.Round,
                    pathEffect = dotEffect,
                )
            }

            null -> {}
        }
        if (dotRadiusDp > 0f && dotColor != null) {
            val r = dotRadiusDp.dp.toPx()
            drawCircle(color = dotColor, radius = r + 1.5.dp.toPx(), center = Offset(cx, cy))
            drawCircle(color = surfaceColor, radius = r * 0.65f, center = Offset(cx, cy))
        }
    }
}

/**
 * Shows the full run of one transit vehicle (origin to terminus), highlighting the segment the user
 * rides and letting them tap any stop to move the map there or open that stop's place page.
 */
@Composable
internal fun TransitTripRunView(
    run: TransitRunState,
    found: RouteStatus.TransitFound,
    ui: DirectionsUi,
    now: Instant,
    modifier: Modifier = Modifier,
) {
    val dark = isAppDark
    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        when (run) {
            is TransitRunState.Loading -> {
                Column(verticalArrangement = Arrangement.spacedBy(Space.md)) {
                    repeat(5) {
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(Space.md)) {
                            SkeletonBar(Modifier.width(48.dp), height = 16.dp)
                            SkeletonBar(Modifier.weight(1f), height = 18.dp)
                        }
                    }
                }
            }

            is TransitRunState.Failed -> {
                if (ui.offlineMode) {
                    Text(
                        "Transit needs a connection",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedButton(
                        onClick = ui.onTurnOffOfflineMode,
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text("Turn off Offline mode")
                    }
                } else if (run.notFound) {
                    Text(
                        "Full run is not available for this line.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                } else {
                    Text(
                        "Couldn't load the full run",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.error,
                    )
                    OutlinedButton(
                        onClick = { ui.onOpenTransitLegRun(run.leg) },
                        modifier = Modifier.heightIn(min = TouchTarget),
                    ) {
                        Text("Try again")
                    }
                }
            }

            is TransitRunState.Found -> {
                val fullLeg = run.run.leg ?: run.leg
                val stops = remember(fullLeg) { fullLeg.allStops() }
                val rideRange = remember(stops, run.leg) { findRideRangeInTripRun(stops, run.leg.from, run.leg.to) }
                val legColor = transitLegColor(fullLeg, dark)
                val focusedPoint = ui.directions.focusedTransitStop
                val summary =
                    factsLine(
                        numberedFact("${stops.size} stops"),
                        fullLeg.agencyName?.takeIf { it.isNotBlank() },
                        if (fullLeg.points.size < 2) "Stops only" else null,
                    )
                Text(
                    summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
                TransitRunStops { timeColWidth, timesInline ->
                    stops.forEachIndexed { idx, stop ->
                        val inRide = rideRange == null || idx in rideRange
                        val roleTag =
                            when {
                                rideRange != null && idx == rideRange.first -> "Board"
                                rideRange != null && idx == rideRange.last -> "Get off"
                                else -> null
                            }
                        val topSegment =
                            if (idx == 0) {
                                null
                            } else {
                                val prevInRide = rideRange == null || (idx - 1) in rideRange
                                TrackSegment.Solid(if (inRide && prevInRide) legColor else legColor.copy(alpha = 0.35f))
                            }
                        val bottomSegment =
                            if (idx == stops.lastIndex) {
                                null
                            } else {
                                val nextInRide = rideRange == null || (idx + 1) in rideRange
                                TrackSegment.Solid(if (inRide && nextInRide) legColor else legColor.copy(alpha = 0.35f))
                            }
                        TransitTimelineStopRow(
                            stop = stop,
                            mode = fullLeg.mode,
                            zone = resolveTransitZone(stop.timeZoneId ?: fullLeg.from.timeZoneId),
                            now = now,
                            legColor = legColor,
                            timeColWidth = timeColWidth,
                            timesInline = timesInline,
                            topSegment = topSegment,
                            bottomSegment = bottomSegment,
                            isMajor = idx == 0 || idx == stops.lastIndex || roleTag != null,
                            focused = stop.point != null && stop.point == focusedPoint,
                            trackTag = "transit-run-track-$idx",
                            onFocusStop = { ui.onFocusTransitStop(stop) },
                            onOpenPlace = { ui.onOpenTransitStopPlace(stop, fullLeg.mode) },
                            preferArrivalTime = idx == stops.lastIndex || (rideRange != null && idx == rideRange.last),
                            muted = !inRide,
                            roleTag = roleTag,
                        )
                    }
                }
            }
        }
        Spacer(Modifier.height(Space.xs))
        TransitAttributionFooter(enrichedBySwiss = found.plan.enrichedBySwiss)
        Spacer(Modifier.height(Space.md))
    }
}

/**
 * Header shown when inspecting a departure's vehicle run from a stop's place page: Back to the
 * stop, coloured line badge, line/headsign title and optional Close action for wide side panels.
 */
@Composable
internal fun DepartureRunHeader(
    run: DepartureRunState,
    onBack: () -> Unit,
    onClose: (() -> Unit)? = null,
    modifier: Modifier = Modifier,
) {
    val leg = run.leg
    val direction = leg.headsign?.takeIf { it.isNotBlank() } ?: run.departure.to.takeIf { it.isNotBlank() }
    val title = leg.lineDetailName?.takeIf { it.isNotBlank() } ?: direction?.let { "→ $it" } ?: run.departure.line
    val sub = if (!leg.lineDetailName.isNullOrBlank()) direction else null
    TransitLegRunHeader(
        leg = leg,
        title = title,
        headsignStyleTitle = leg.lineDetailName.isNullOrBlank() && direction != null,
        subtitle = sub?.takeIf { it.isNotBlank() },
        backDescription = "Back to stop",
        onBack = onBack,
        modifier = modifier,
        trailing =
            onClose?.let { close ->
                {
                    IconButton(onClick = close) {
                        Icon(AppIcons.Close, contentDescription = "Close")
                    }
                }
            },
    )
}

/**
 * Full vehicle run body opened by tapping a departure row: dims stops passed before the tapped
 * stop, highlights this stop, shows cancellations in red, notes shape-free fallback runs, and lets
 * the user tap any stop to focus the map or open that stop's place page.
 */
@Composable
internal fun DepartureRunBody(
    run: DepartureRunState,
    now: Instant,
    onFocusStop: (TransitStopPoint) -> Unit,
    onOpenStopPlace: (TransitStopPoint, TransitLegMode?) -> Unit,
    onOpenLink: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val fullLeg = run.leg
    val stops = remember(fullLeg) { fullLeg.allStops() }
    val boardIdx = run.boardStopIndex
    val legColor = transitLegColor(fullLeg, isAppDark)
    val focusedPoint = run.focusedStop?.point
    val cancelledRun = fullLeg.cancelled || (stops.isNotEmpty() && stops.all { it.cancelled })
    val summary =
        factsLine(
            numberedFact("${stops.size} stops"),
            fullLeg.agencyName?.takeIf { it.isNotBlank() },
            if (!run.hasShape) "Stops only" else null,
            if (run.notUpdated) "Not updated" else null,
        )

    Column(
        modifier.fillMaxWidth().padding(horizontal = Space.lg, vertical = Space.xs),
        verticalArrangement = Arrangement.spacedBy(Space.sm),
    ) {
        if (cancelledRun) {
            Text(
                "Cancelled",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.error,
            )
        }
        Text(
            summary,
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TransitRunStops { timeColWidth, timesInline ->
            stops.forEachIndexed { idx, stop ->
                val passedBefore = boardIdx != null && idx < boardIdx
                val isThisStop = boardIdx != null && idx == boardIdx
                val topSegment =
                    if (idx == 0) {
                        null
                    } else {
                        val prevPassed = boardIdx != null && (idx - 1) < boardIdx
                        TrackSegment.Solid(if (!passedBefore && !prevPassed) legColor else legColor.copy(alpha = 0.35f))
                    }
                val bottomSegment =
                    if (idx == stops.lastIndex) {
                        null
                    } else {
                        val nextPassed = boardIdx != null && (idx + 1) < boardIdx
                        TrackSegment.Solid(if (!passedBefore && !nextPassed) legColor else legColor.copy(alpha = 0.35f))
                    }
                TransitTimelineStopRow(
                    stop = stop,
                    mode = fullLeg.mode,
                    zone = resolveTransitZone(stop.timeZoneId ?: run.hostBoard.timeZoneId ?: fullLeg.from.timeZoneId),
                    now = now,
                    legColor = legColor,
                    timeColWidth = timeColWidth,
                    timesInline = timesInline,
                    topSegment = topSegment,
                    bottomSegment = bottomSegment,
                    isMajor = idx == 0 || idx == stops.lastIndex || isThisStop,
                    focused = stop.point != null && stop.point == focusedPoint,
                    onFocusStop = { onFocusStop(stop) },
                    onOpenPlace = { onOpenStopPlace(stop, fullLeg.mode) },
                    preferArrivalTime = idx == stops.lastIndex,
                    muted = passedBefore,
                    roleTag = if (isThisStop) "This stop" else null,
                )
            }
        }
        Spacer(Modifier.height(Space.xs))
        val credit =
            if (run.tripId != null && run.hostBoard.api == DeparturesApi.TransportApi) {
                ServerDefaults.transitous
            } else {
                run.hostBoard.credit ?: ServerDefaults.transitous
            }
        Box(
            Modifier
                .heightIn(min = TouchTarget)
                .widthIn(min = TouchTarget)
                .clickable(role = Role.Button, onClickLabel = "Open") { onOpenLink(credit.url) }
                .padding(vertical = Space.xs),
            contentAlignment = Alignment.CenterStart,
        ) {
            LinkLabelText(
                credit.label,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                textDecoration = TextDecoration.Underline,
            )
        }
        Spacer(Modifier.height(Space.md))
    }
}

private fun isMeaningfulWalk(leg: TransitLeg): Boolean = leg.durationSeconds >= 60 || (leg.distanceMeters ?: 0.0) >= 50.0

private fun walkText(
    leg: TransitLeg,
    unit: DistanceUnit = DistanceUnit.Kilometres,
): String {
    val dur = durationFact(leg.durationSeconds.toDouble())
    val dist =
        leg.distanceMeters
            ?.takeIf { it >= 10.0 }
            ?.let { " (${unbrokenFact(formatDistance(it, unit))})" }
            .orEmpty()
    return "$dur$dist"
}

/**
 * Dialog for picking `Depart at` or `Arrive by`, day offset (`Today`, `Tomorrow`, `+2 days`), and time.
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun TransitTimeDialog(
    choice: TransitTimeChoice,
    now: Instant,
    zone: TimeZone,
    onDismiss: () -> Unit,
    onConfirm: (TransitTimeChoice) -> Unit,
) {
    val baseInstant = choice.at ?: now
    val baseLocal = baseInstant.toLocalDateTime(zone)
    val today = now.toLocalDateTime(zone).date
    val initialDayOffset =
        when (baseLocal.date) {
            today -> 0
            today.plus(DatePeriod(days = 1)) -> 1
            today.plus(DatePeriod(days = 2)) -> 2
            else -> 0
        }
    var mode by remember { mutableStateOf(choice.mode) }
    var dayOffset by remember { mutableIntStateOf(initialDayOffset) }
    val timeState = rememberTimePickerState(initialHour = baseLocal.hour, initialMinute = baseLocal.minute, is24Hour = true)

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("Departure or arrival") },
        text = {
            Column(
                Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(Space.md),
            ) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Space.sm),
                    verticalArrangement = Arrangement.spacedBy(Space.xs),
                ) {
                    FilterChip(
                        selected = mode == TransitTimeMode.DepartAt,
                        onClick = { mode = TransitTimeMode.DepartAt },
                        label = { Text("Depart at") },
                    )
                    FilterChip(
                        selected = mode == TransitTimeMode.ArriveBy,
                        onClick = { mode = TransitTimeMode.ArriveBy },
                        label = { Text("Arrive by") },
                    )
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(Space.xs),
                    verticalArrangement = Arrangement.spacedBy(Space.xs),
                ) {
                    listOf(0 to "Today", 1 to "Tomorrow", 2 to "+2 days").forEach { (offset, label) ->
                        FilterChip(
                            selected = dayOffset == offset,
                            onClick = { dayOffset = offset },
                            label = { Text(label) },
                        )
                    }
                }
                TimeInput(state = timeState)
            }
        },
        confirmButton = {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(Space.sm, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(Space.xs),
            ) {
                TextButton(onClick = onDismiss) { Text("Cancel") }
                TextButton(onClick = { onConfirm(TransitTimeChoice(TransitTimeMode.DepartAt, null)) }) {
                    Text("Now")
                }
                TextButton(
                    onClick = {
                        val date = today.plus(DatePeriod(days = dayOffset))
                        val dt = LocalDateTime(date, LocalTime(timeState.hour, timeState.minute))
                        onConfirm(TransitTimeChoice(mode, dt.toInstant(zone)))
                    },
                ) {
                    Text("Apply")
                }
            }
        },
    )
}
